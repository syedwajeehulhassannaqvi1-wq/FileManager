package com.wajeeh.fmedit;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.media.MediaMuxer;
import android.net.Uri;
import android.os.Build;
import android.view.Surface;

import com.wajeeh.filemanager.Logger;
import com.wajeeh.fmplayer.EditMath;
import com.wajeeh.fmplayer.FmAudioConvert;
import com.wajeeh.fmplayer.FmPcm;
import com.wajeeh.fmplayer.FmResampler;
import com.wajeeh.fmplayer.FmTimeStretch;
import com.wajeeh.fmplayer.FrameGeometry;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

public final class MediaTranscoder {
    private MediaTranscoder() {
    }

    public static final class Clip {
        public final Uri uri;
        public final long startUs;
        public final long endUs;

        public Clip(Uri uri, long startUs, long endUs) {
            this.uri = uri;
            this.startUs = startUs;
            this.endUs = endUs;
        }
    }

    public static final class Job {
        public final List<Clip> clips = new ArrayList<Clip>();
        public boolean video = true;
        public boolean audio = true;
        public boolean copyVideo = false;
        public boolean exactSound = false;
        public float speed = 1f;
        public boolean keepPitch = true;
        public int maxFps = 0;
        public int maxShortSide = 0;
        public int videoBitrate = 0;
        public float bitrateFactor = 1f;
        public long fixedLengthUs = 0;
        String madeSoundEncoder;

        public boolean holdFirstPicture = false;
        public boolean cleanJoins = false;
        public boolean keepChannels = false;
        public boolean skipBadSound = false;
        public boolean soundLeftOut = false;
        private long madeFrames, madeLengthUs;

        public long madeSoundUs() {
            return madeSoundRate > 0 ? madeFrames * 1000000L / madeSoundRate : 0;
        }

        public long madeLengthUs() {
            return madeLengthUs;
        }

        public String madeSoundEncoder() {
            return madeSoundEncoder;
        }

        int madeSoundRate, madeSoundChannels, madeSoundBitrate;
        public int audioRate = 0;
        public int audioBitrate = 0;
        public int turn = 0;
        public boolean mirrorH = false, mirrorV = false;
        public float aspect = 0f;

        boolean changesPicture() {
            return turn != 0 || mirrorH || mirrorV || aspect > 0f;
        }
    }

    public interface Progress {
        void onProgress(int percent);
    }

    public static final class CancelledException extends Exception {
        private static final long serialVersionUID = 1L;

        public CancelledException() {
            super("cancelled");
        }
    }

    private static final class ClipInfo {
        Clip clip;
        int videoIndex = -1, audioIndex = -1;
        long durationUs = 0;
        int width, height, rotation;
        float fps = 30f;
        String videoMime;
        long videoBps;
        int audioRate, audioChannels;
    }

    private static ClipInfo probe(Context ctx, Clip clip) throws IOException {
        ClipInfo ci = new ClipInfo();
        ci.clip = clip;
        MediaExtractor ex = new MediaExtractor();
        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        try {
            ex.setDataSource(ctx, clip.uri, null);
            MediaFormat vf = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String mime = f.containsKey(MediaFormat.KEY_MIME) ? f.getString(MediaFormat.KEY_MIME) : null;
                if (mime == null) continue;
                if (f.containsKey(MediaFormat.KEY_DURATION)) ci.durationUs = Math.max(ci.durationUs, f.getLong(MediaFormat.KEY_DURATION));
                if (mime.startsWith("video/") && ci.videoIndex < 0) {
                    ci.videoIndex = i;
                    vf = f;
                    ci.videoMime = mime;
                } else if (mime.startsWith("audio/") && ci.audioIndex < 0) {
                    ci.audioIndex = i;
                    if (f.containsKey(MediaFormat.KEY_SAMPLE_RATE)) ci.audioRate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    if (f.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) ci.audioChannels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                }
            }
            try {
                mmr.setDataSource(ctx, clip.uri);
            } catch (Throwable ignored) {
            }
            if (ci.durationUs <= 0) {
                try {
                    String d = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
                    if (d != null) ci.durationUs = Long.parseLong(d.trim()) * 1000L;
                } catch (Throwable ignored) {
                }
            }
            if (vf != null) {
                ci.width = vf.getInteger(MediaFormat.KEY_WIDTH);
                ci.height = vf.getInteger(MediaFormat.KEY_HEIGHT);
                if (vf.containsKey(MediaFormat.KEY_ROTATION)) {
                    ci.rotation = vf.getInteger(MediaFormat.KEY_ROTATION);
                } else {
                    try {
                        String r = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
                        if (r != null) ci.rotation = Integer.parseInt(r.trim());
                    } catch (Throwable ignored) {
                        ci.rotation = 0;
                    }
                }
                ci.rotation = ((ci.rotation % 360) + 360) % 360;
                if (ci.rotation % 90 != 0) ci.rotation = 0;
                if (vf.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                    try {
                        ci.fps = vf.getInteger(MediaFormat.KEY_FRAME_RATE);
                    } catch (Throwable t) {
                        try {
                            ci.fps = vf.getFloat(MediaFormat.KEY_FRAME_RATE);
                        } catch (Throwable ignored) {
                            ci.fps = 30f;
                        }
                    }
                }
                if (ci.fps < 1f || ci.fps > 240f) ci.fps = 30f;
                if (vf.containsKey(MediaFormat.KEY_BIT_RATE)) {
                    ci.videoBps = vf.getInteger(MediaFormat.KEY_BIT_RATE);
                } else {
                    try {
                        String b = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE);
                        if (b != null) {
                            long all = Long.parseLong(b.trim());
                            ci.videoBps = ci.audioIndex >= 0 ? all - 128000 : all;
                        }
                    } catch (Throwable ignored) {
                        ci.videoBps = 0;
                    }
                }
            }
        } catch (IOException e) {
            throw e;
        } catch (Throwable t) {
            throw new IOException("This file cannot be read: " + t.getMessage());
        } finally {
            ex.release();
            try {
                mmr.release();
            } catch (Throwable ignored) {
            }
        }
        return ci;
    }

    private static boolean canDecodeSound(Context ctx, ClipInfo ci) {
        MediaExtractor ex = new MediaExtractor();
        try {
            ex.setDataSource(ctx, ci.clip.uri, null);
            MediaCodec dec = openDecoder(ex.getTrackFormat(ci.audioIndex), null, false);
            dec.stop();
            dec.release();
            return true;
        } catch (Exception e) {
            Logger.log("Editor: this sound cannot be decoded here: " + e.getMessage());
            return false;
        } finally {
            ex.release();
        }
    }

    private static boolean isSoftware(MediaCodecInfo i) {
        if (Build.VERSION.SDK_INT >= 29) return i.isSoftwareOnly();
        String n = i.getName().toLowerCase(Locale.ROOT);
        return n.startsWith("omx.google.") || n.startsWith("c2.android.");
    }

    private static List<MediaCodecInfo> codecs(String mime, boolean encoder, boolean hardwareFirst) {
        List<MediaCodecInfo> hw = new ArrayList<MediaCodecInfo>();
        List<MediaCodecInfo> sw = new ArrayList<MediaCodecInfo>();
        for (MediaCodecInfo info : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
            if (info.isEncoder() != encoder) continue;
            if (info.getName().toLowerCase(Locale.ROOT).contains(".secure")) continue;
            boolean ok = false;
            for (String t : info.getSupportedTypes()) if (t.equalsIgnoreCase(mime)) ok = true;
            if (!ok) continue;
            if (isSoftware(info)) sw.add(info);
            else hw.add(info);
        }
        List<MediaCodecInfo> all = new ArrayList<MediaCodecInfo>();
        all.addAll(hardwareFirst ? hw : sw);
        all.addAll(hardwareFirst ? sw : hw);
        return all;
    }

    private static MediaCodec openDecoder(MediaFormat fmt, Surface surface, boolean hardwareFirst) throws IOException {
        String mime = fmt.getString(MediaFormat.KEY_MIME);
        Throwable last = null;
        for (MediaCodecInfo info : codecs(mime, false, hardwareFirst)) {
            MediaCodec c = null;
            try {
                c = MediaCodec.createByCodecName(info.getName());
                c.configure(fmt, surface, null, 0);
                c.start();
                return c;
            } catch (Throwable t) {
                last = t;
                if (c != null) {
                    try {
                        c.release();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        throw new IOException("This phone cannot decode " + mime + (last != null ? " (" + last.getMessage() + ")" : ""));
    }

    private static final class MuxSink {
        final MediaMuxer mux;
        final int expected;
        int added = 0;
        boolean started = false;
        long lastVideoUs = -1, lastAudioUs = -1;
        long firstVideoUs = -1;
        int videoTrack = -1;
        final List<Object[]> pending = new ArrayList<Object[]>();

        MuxSink(MediaMuxer mux, int expected) {
            this.mux = mux;
            this.expected = expected;
        }

        int addTrack(MediaFormat f) {
            int t = mux.addTrack(f);
            added++;
            if (added == expected) {
                mux.start();
                started = true;
                for (Object[] p : pending) {
                    mux.writeSampleData((Integer) p[0], ByteBuffer.wrap((byte[]) p[1]), (MediaCodec.BufferInfo) p[2]);
                }
                pending.clear();
            }
            return t;
        }

        void write(int track, boolean video, ByteBuffer buf, MediaCodec.BufferInfo info) {
            long last = video ? lastVideoUs : lastAudioUs;
            long pts = info.presentationTimeUs;
            if (pts < last) pts = last;
            if (video) {
                lastVideoUs = pts;
                videoTrack = track;
                if (firstVideoUs < 0) firstVideoUs = pts;
            } else {
                lastAudioUs = pts;
            }
            if (started) {
                MediaCodec.BufferInfo bi = new MediaCodec.BufferInfo();
                bi.set(info.offset, info.size, pts, info.flags);
                buf.position(info.offset);
                buf.limit(info.offset + info.size);
                mux.writeSampleData(track, buf, bi);
            } else {
                byte[] data = new byte[info.size];
                buf.position(info.offset);
                buf.limit(info.offset + info.size);
                buf.get(data);
                MediaCodec.BufferInfo bi = new MediaCodec.BufferInfo();
                bi.set(0, info.size, pts, info.flags);
                pending.add(new Object[]{track, data, bi});
            }
        }
    }

    private interface Stage {
        boolean step() throws Exception;

        boolean finished();

        long outPtsUs();

        void release();
    }

    private static final class PcmQueue {
        byte[] buf = new byte[1 << 16];
        int rd = 0, wr = 0;

        int size() {
            return wr - rd;
        }

        void putShorts(short[] s, int off, int count) {
            int bytes = count * 2;
            if (wr + bytes > buf.length) {
                if (rd > 0) {
                    System.arraycopy(buf, rd, buf, 0, wr - rd);
                    wr -= rd;
                    rd = 0;
                }
                if (wr + bytes > buf.length) buf = Arrays.copyOf(buf, Math.max(buf.length * 2, wr + bytes));
            }
            for (int i = 0; i < count; i++) {
                short v = s[off + i];
                buf[wr++] = (byte) (v & 0xff);
                buf[wr++] = (byte) ((v >> 8) & 0xff);
            }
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

    private static final class AudioStage implements Stage {
        private final Context ctx;
        private final Job job;
        private final List<ClipInfo> infos;
        private final MuxSink sink;
        private final AtomicBoolean cancel;

        private int clipIdx = 0;
        private MediaExtractor ex;
        private MediaCodec dec;
        private boolean exDone, decDone, fmtKnown;
        private int srcRate, srcCh, pcmEnc;
        private FmResampler resampler;

        private MediaCodec enc;
        private int outRate, outCh;
        private int track = -1;
        private boolean inputEnded = false, eosSent = false, done = false;
        private long fedFrames = 0;
        private final long[] offsetsUs;
        private long silenceBefore = 0;
        private int silenceDoneFor = 0;
        private long silenceFirst = 0;
        private int quietSkipped = 0;
        private boolean quietLeading = false;
        private long clipQueued = 0;
        private static final int QUIET_MAX = 3072;
        private int fadedIn = 0;
        private final PcmQueue q = new PcmQueue();
        private FmTimeStretch stretch;

        private byte[] raw = new byte[0];
        private short[] shorts = new short[0], conv = new short[0], rs = new short[0], st = new short[4096 * 2];
        private final MediaCodec.BufferInfo dinfo = new MediaCodec.BufferInfo();
        private final MediaCodec.BufferInfo einfo = new MediaCodec.BufferInfo();

        AudioStage(Context ctx, Job job, List<ClipInfo> infos, long[] offsetsUs, MuxSink sink, AtomicBoolean cancel) {
            this.offsetsUs = offsetsUs;
            this.ctx = ctx;
            this.job = job;
            this.infos = infos;
            this.sink = sink;
            this.cancel = cancel;
        }

        @Override public boolean finished() {
            return done;
        }

        @Override public long outPtsUs() {
            return outRate > 0 ? fedFrames * 1000000L / outRate : 0;
        }

        private void openClip() throws IOException {
            ClipInfo ci = infos.get(clipIdx);
            ex = new MediaExtractor();
            ex.setDataSource(ctx, ci.clip.uri, null);
            ex.selectTrack(ci.audioIndex);
            MediaFormat f = ex.getTrackFormat(ci.audioIndex);
            boolean readAll = job.exactSound && "audio/mpeg".equals(f.getString(MediaFormat.KEY_MIME));
            if (ci.clip.startUs > 0 && !readAll) ex.seekTo(ci.clip.startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            while (readAll && ex.getSampleTime() >= 0 && ex.getSampleTime() < ci.clip.startUs - 200000 && ex.advance()) {
                if (cancel.get()) break;
            }
            if (job.keepChannels) f.setInteger("max-output-channel-count", 99);
            dec = openDecoder(f, null, false);
            exDone = false;
            decDone = false;
            fmtKnown = false;
            resampler = null;
            if (stretch != null) stretch.reset();
            quietLeading = cleaning() && offsetsUs == null && clipIdx > 0;
            fadedIn = 0;
            quietSkipped = 0;
            clipQueued = 0;
        }

        private boolean cleaning() {
            return job.cleanJoins && job.speed == 1f;
        }

        private int heldBytes() {
            return cleaning() && clipIdx < infos.size() - 1 ? QUIET_MAX * 2 * outCh : 0;
        }

        private void closeClip() {
            if (dec != null) {
                try {
                    dec.stop();
                } catch (Throwable ignored) {
                }
                try {
                    dec.release();
                } catch (Throwable ignored) {
                }
                dec = null;
            }
            if (ex != null) {
                ex.release();
                ex = null;
            }
        }

        private void createEncoder() throws IOException {
            if (job.audioRate > 0) outRate = Math.min(48000, job.audioRate);
            else outRate = Math.min(48000, srcRate);
            outCh = srcCh == 1 ? 1 : job.keepChannels && srcCh <= 6 ? srcCh : 2;
            int bitrate = job.audioBitrate > 0 ? job.audioBitrate : (outCh == 1 ? 64000 : 128000);
            MediaFormat f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, outRate, outCh);
            f.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
            f.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
            Throwable last = null;
            for (MediaCodecInfo info : codecs(MediaFormat.MIMETYPE_AUDIO_AAC, true, false)) {
                MediaCodec c = null;
                try {
                    c = MediaCodec.createByCodecName(info.getName());
                    c.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                    c.start();
                    enc = c;
                    break;
                } catch (Throwable t) {
                    last = t;
                    if (c != null) {
                        try {
                            c.release();
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
            if (enc == null) throw new IOException("This phone cannot make AAC sound" + (last != null ? " (" + last.getMessage() + ")" : ""));
            if (job.speed != 1f && job.keepPitch) {
                stretch = new FmTimeStretch(outRate, outCh);
                stretch.setSpeed(job.speed);
            }
            job.madeSoundEncoder = enc.getName();
            job.madeSoundRate = outRate;
            job.madeSoundChannels = outCh;
            job.madeSoundBitrate = bitrate;
            Logger.log("Editor audio encoder: " + outRate + " Hz, " + outCh + " ch, " + bitrate + " bps");
        }

        private void learnFormat(MediaFormat f) throws IOException {
            srcRate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE);
            srcCh = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
            pcmEnc = f.containsKey(MediaFormat.KEY_PCM_ENCODING) ? f.getInteger(MediaFormat.KEY_PCM_ENCODING) : FmPcm.ENC_16BIT;
            if (enc == null) {
                createEncoder();
                if (offsetsUs != null) silenceFirst = EditMath.silenceFrames(offsetsUs[clipIdx], 0, outRate);
                silenceDoneFor = clipIdx;
            }
            int inRate = job.keepPitch ? srcRate : Math.round(srcRate * job.speed);
            resampler = inRate != outRate ? new FmResampler(outCh, inRate, outRate) : null;
            fmtKnown = true;
        }

        private void handleDecoded(ByteBuffer ob, int offset, int size, long ptsUs) {
            int bps = FmPcm.bytesPerSample(pcmEnc);
            int samples = size / bps;
            int frames = samples / srcCh;
            if (frames <= 0) return;
            if (raw.length < size) raw = new byte[size];
            ob.position(offset);
            ob.limit(offset + size);
            ob.get(raw, 0, size);
            if (shorts.length < samples) shorts = new short[samples];
            FmPcm.toShorts(raw, 0, size, pcmEnc, shorts, 0);
            Clip c = infos.get(clipIdx).clip;
            int from = 0, to = frames;
            if (c.startUs > 0 && ptsUs < c.startUs) from = (int) Math.min(frames, (c.startUs - ptsUs) * srcRate / 1000000L);
            if (c.endUs >= 0) to = (int) Math.max(0, Math.min(frames, (c.endUs - ptsUs) * srcRate / 1000000L));
            if (job.exactSound) {
                int[] w = PcmCutter.window(ptsUs, c.startUs, c.endUs, srcRate, frames);
                from = w[0];
                to = w[1];
            }
            if (from >= to) return;
            int n = to - from;
            if (conv.length < n * outCh) conv = new short[n * outCh];
            FmAudioConvert.channels(shorts, from * srcCh, n, srcCh, outCh, conv, 0);
            short[] data = conv;
            int count = n;
            if (resampler != null) {
                int max = resampler.maxOutFrames(n);
                if (rs.length < max * outCh) rs = new short[max * outCh];
                count = resampler.process(conv, 0, n, rs, 0);
                data = rs;
            }
            if (count <= 0) return;
            if (stretch != null) {
                stretch.write(data, 0, count);
                drainStretch();
            } else {
                int first = 0;
                while (quietLeading && first < count && quietSkipped < QUIET_MAX
                        && JoinEdges.quiet(data, first * outCh, outCh)) {
                    first++;
                    quietSkipped++;
                }
                if (first < count) quietLeading = false;
                if (cleaning() && clipIdx > 0) {
                    fadedIn += JoinEdges.rise(data, first * outCh, count - first, outCh, fadedIn, outRate / 200);
                }
                q.putShorts(data, first * outCh, (count - first) * outCh);
                clipQueued += count - first;
            }
        }

        private void drainStretch() {
            int got;
            while ((got = stretch.read(st, 0, 4096)) > 0) q.putShorts(st, 0, got * outCh);
        }

        private boolean feedEncoder() {
            boolean did = false;
            int frameBytes = 2 * outCh;
            while (silenceFirst > 0) {
                int ei = enc.dequeueInputBuffer(0);
                if (ei < 0) return did;
                ByteBuffer ib = enc.getInputBuffer(ei);
                ib.clear();
                int frames = (int) Math.min(silenceFirst, Math.min(4096, ib.capacity() / frameBytes));
                ib.put(new byte[frames * frameBytes]);
                enc.queueInputBuffer(ei, 0, frames * frameBytes, fedFrames * 1000000L / outRate, 0);
                fedFrames += frames;
                silenceFirst -= frames;
                did = true;
            }
            while (q.size() - heldBytes() >= frameBytes) {
                int ei = enc.dequeueInputBuffer(0);
                if (ei < 0) break;
                ByteBuffer ib = enc.getInputBuffer(ei);
                ib.clear();
                int max = ib.capacity() - ib.capacity() % frameBytes;
                int ready = q.size() - heldBytes();
                int n = Math.min(max, ready - ready % frameBytes);
                q.take(ib, n);
                enc.queueInputBuffer(ei, 0, n, fedFrames * 1000000L / outRate, 0);
                fedFrames += n / frameBytes;
                did = true;
            }
            if (inputEnded && !eosSent && q.size() < frameBytes) {
                int ei = enc.dequeueInputBuffer(0);
                if (ei >= 0) {
                    enc.queueInputBuffer(ei, 0, 0, fedFrames * 1000000L / outRate, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                    eosSent = true;
                    did = true;
                }
            }
            return did;
        }

        private boolean drainEncoder() {
            boolean did = false;
            while (true) {
                int oi = enc.dequeueOutputBuffer(einfo, 0);
                if (oi == MediaCodec.INFO_TRY_AGAIN_LATER) return did;
                did = true;
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = sink.addTrack(enc.getOutputFormat());
                    continue;
                }
                if (oi < 0) continue;
                ByteBuffer ob = enc.getOutputBuffer(oi);
                boolean config = (einfo.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0;
                if (!config && einfo.size > 0 && ob != null && track >= 0) sink.write(track, false, ob, einfo);
                enc.releaseOutputBuffer(oi, false);
                if ((einfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                    job.madeFrames = fedFrames;
                    done = true;
                    return true;
                }
            }
        }

        @Override public boolean step() throws Exception {
            if (done) return false;
            boolean did = false;
            if (enc != null) {
                did |= drainEncoder();
                if (done) return true;
                did |= feedEncoder();
            }
            if (clipIdx >= infos.size()) {
                inputEnded = true;
                if (enc == null) throw new IOException("There is no sound that could be used");
                return did;
            }
            ClipInfo ci = infos.get(clipIdx);
            if (ci.audioIndex < 0) {
                clipIdx++;
                return true;
            }
            if (dec == null) {
                if (enc != null && offsetsUs != null && clipIdx > silenceDoneFor) {
                    silenceBefore = EditMath.silenceFrames(offsetsUs[clipIdx],
                            fedFrames + q.size() / (2 * outCh), outRate);
                    silenceDoneFor = clipIdx;
                }
                if (silenceBefore > 0) {
                    if (q.size() >= (1 << 17)) return did;
                    int frames = (int) Math.min(silenceBefore, 4096);
                    q.putShorts(new short[frames * outCh], 0, frames * outCh);
                    silenceBefore -= frames;
                    return true;
                }
                openClip();
                return true;
            }
            if (!exDone) {
                int ii = dec.dequeueInputBuffer(0);
                if (ii >= 0) {
                    ByteBuffer ib = dec.getInputBuffer(ii);
                    int n = ex.readSampleData(ib, 0);
                    long ts = n < 0 ? -1 : ex.getSampleTime();
                    if (n < 0 || (ci.clip.endUs >= 0 && ts > ci.clip.endUs + 500000L)) {
                        dec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                        exDone = true;
                    } else {
                        dec.queueInputBuffer(ii, 0, n, ts, 0);
                        ex.advance();
                    }
                    did = true;
                }
            }
            if (!decDone && q.size() < (1 << 20)) {
                int oi = dec.dequeueOutputBuffer(dinfo, 1000);
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    learnFormat(dec.getOutputFormat());
                    did = true;
                } else if (oi >= 0) {
                    if (!fmtKnown) learnFormat(dec.getOutputFormat());
                    if (dinfo.size > 0) handleDecoded(dec.getOutputBuffer(oi), dinfo.offset, dinfo.size, dinfo.presentationTimeUs);
                    dec.releaseOutputBuffer(oi, false);
                    if ((dinfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) decDone = true;
                    did = true;
                }
            }
            if (decDone) {
                if (stretch != null && fmtKnown) {
                    stretch.flush();
                    drainStretch();
                }
                if (heldBytes() > 0) {
                    if (offsetsUs == null) {
                        q.wr -= JoinEdges.quietTail(q.buf, q.rd, q.wr, outCh,
                                (int) Math.min(QUIET_MAX, clipQueued));
                    }
                    JoinEdges.fall(q.buf, q.rd, q.wr, outCh, outRate / 200);
                }
                closeClip();
                clipIdx++;
                did = true;
            }
            return did;
        }

        @Override public void release() {
            closeClip();
            if (enc != null) {
                try {
                    enc.stop();
                } catch (Throwable ignored) {
                }
                try {
                    enc.release();
                } catch (Throwable ignored) {
                }
                enc = null;
            }
        }
    }

    private static final class VideoStage implements Stage {
        private final Context ctx;
        private final Job job;
        private final List<ClipInfo> infos;
        private final long[] offsetsUs;
        private final MuxSink sink;

        private MediaCodec enc;
        private Surface encInput;
        private GlBridge gl;
        private int track = -1;
        private int outW, outH;
        private final boolean bake;
        private final int targetBitrate;
        private boolean done = false, eosSignalled = false;

        private int clipIdx = 0;
        private MediaExtractor ex;
        private MediaCodec dec;
        private boolean exDone = false;
        private long lastOutUs = -1;
        private long outPtsUs = 0;
        private int framesWritten = 0;
        private final MediaCodec.BufferInfo dinfo = new MediaCodec.BufferInfo();
        private final MediaCodec.BufferInfo einfo = new MediaCodec.BufferInfo();

        VideoStage(Context ctx, Job job, List<ClipInfo> infos, long[] offsetsUs, MuxSink sink) throws IOException {
            this.ctx = ctx;
            this.job = job;
            this.infos = infos;
            this.offsetsUs = offsetsUs;
            this.sink = sink;
            ClipInfo first = infos.get(0);
            boolean turnsDiffer = false;
            for (ClipInfo ci : infos) if (ci.rotation != first.rotation) turnsDiffer = true;
            this.bake = job.changesPicture() || turnsDiffer;
            int[] shown = shownSize(first);
            int[] size = EditMath.outputSize(shown[0], shown[1], job.maxShortSide);
            float encFps = Math.min(60f, Math.max(1f, first.fps * Math.max(1f, job.speed)));
            boolean hevcLike = first.videoMime != null && (first.videoMime.contains("hevc") || first.videoMime.contains("av01")
                    || first.videoMime.contains("vp9"));
            int bitrate = job.videoBitrate > 0 ? EditMath.cappedBitrate(job.videoBitrate, first.videoBps)
                    : (int) Math.min(60000000L, (long) (job.bitrateFactor
                    * EditMath.suggestVideoBitrate(first.videoBps, hevcLike, size[0], size[1], first.fps)));
            targetBitrate = bitrate;
            if (job.maxFps > 0) encFps = job.maxFps;
            createEncoder(size, bitrate, Math.round(encFps));
            try {
                gl = new GlBridge(encInput, outW, outH);
            } catch (RuntimeException e) {
                release();
                throw new IOException("The picture scaler could not start: " + e.getMessage());
            }
            Logger.log("Editor video encoder: " + outW + "x" + outH + ", " + bitrate + " bps, " + Math.round(encFps) + " fps");
        }

        @Override public boolean finished() {
            return done;
        }

        @Override public long outPtsUs() {
            return outPtsUs;
        }

        private int totalTurn(ClipInfo ci) {
            return bake ? (ci.rotation + job.turn) % 360 : 0;
        }

        private int[] shownSize(ClipInfo ci) {
            int[] t = FrameGeometry.turnedSize(ci.width, ci.height, totalTurn(ci));
            return FrameGeometry.croppedSize(t[0], t[1], job.aspect);
        }

        private void createEncoder(int[] wanted, int bitrate, int fps) throws IOException {
            List<int[]> sizes = new ArrayList<int[]>();
            sizes.add(wanted);
            int[] a16 = EditMath.align16(wanted);
            if (a16[0] != wanted[0] || a16[1] != wanted[1]) sizes.add(a16);
            Throwable last = null;
            for (MediaCodecInfo info : codecs(MediaFormat.MIMETYPE_VIDEO_AVC, true, true)) {
                MediaCodecInfo.VideoCapabilities caps;
                try {
                    caps = info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).getVideoCapabilities();
                } catch (Throwable t) {
                    continue;
                }
                for (int[] sz : sizes) {
                    if (caps != null && !caps.isSizeSupported(sz[0], sz[1])) continue;
                    for (int attempt = 0; attempt < 2; attempt++) {
                        MediaCodec c = null;
                        try {
                            MediaFormat f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, sz[0], sz[1]);
                            f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
                            int br = bitrate;
                            if (caps != null) br = caps.getBitrateRange().clamp(br);
                            f.setInteger(MediaFormat.KEY_BIT_RATE, br);
                            f.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
                            f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2);
                            if (attempt == 0) f.setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileHigh);
                            c = MediaCodec.createByCodecName(info.getName());
                            c.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                            encInput = c.createInputSurface();
                            c.start();
                            enc = c;
                            outW = sz[0];
                            outH = sz[1];
                            return;
                        } catch (Throwable t) {
                            last = t;
                            if (c != null) {
                                try {
                                    c.release();
                                } catch (Throwable ignored) {
                                }
                            }
                            encInput = null;
                        }
                    }
                }
            }
            throw new IOException("This phone cannot make H.264 video of this size" + (last != null ? " (" + last.getMessage() + ")" : ""));
        }

        private void openClip() throws IOException {
            ClipInfo ci = infos.get(clipIdx);
            ex = new MediaExtractor();
            ex.setDataSource(ctx, ci.clip.uri, null);
            ex.selectTrack(ci.videoIndex);
            MediaFormat f = ex.getTrackFormat(ci.videoIndex);
            f.setInteger(MediaFormat.KEY_ROTATION, 0);
            if (ci.clip.startUs > 0) ex.seekTo(ci.clip.startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            dec = openDecoder(f, gl.getDecoderSurface(), true);
            int[] shown = shownSize(ci);
            float[] scale = FrameGeometry.fit(shown[0], shown[1], outW, outH);
            gl.setLayout(FrameGeometry.sourceCorners(ci.width, ci.height, totalTurn(ci), job.mirrorH, job.mirrorV,
                    job.aspect), scale[0], scale[1]);
            exDone = false;
        }

        private void closeClip() {
            if (dec != null) {
                try {
                    dec.stop();
                } catch (Throwable ignored) {
                }
                try {
                    dec.release();
                } catch (Throwable ignored) {
                }
                dec = null;
            }
            if (ex != null) {
                ex.release();
                ex = null;
            }
        }

        private boolean drainEncoder() {
            boolean did = false;
            while (true) {
                int oi = enc.dequeueOutputBuffer(einfo, 0);
                if (oi == MediaCodec.INFO_TRY_AGAIN_LATER) return did;
                did = true;
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = sink.addTrack(enc.getOutputFormat());
                    continue;
                }
                if (oi < 0) continue;
                ByteBuffer ob = enc.getOutputBuffer(oi);
                boolean config = (einfo.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0;
                if (!config && einfo.size > 0 && ob != null && track >= 0) {
                    sink.write(track, true, ob, einfo);
                    framesWritten++;
                }
                enc.releaseOutputBuffer(oi, false);
                if ((einfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                    done = true;
                    return true;
                }
            }
        }

        @Override public boolean step() throws Exception {
            if (done) return false;
            boolean did = drainEncoder();
            if (done) return true;
            if (clipIdx >= infos.size()) {
                if (!eosSignalled) {
                    if (framesWritten == 0 && lastOutUs < 0) throw new IOException("No picture could be read from the file");
                    enc.signalEndOfInputStream();
                    eosSignalled = true;
                    did = true;
                }
                return did;
            }
            ClipInfo ci = infos.get(clipIdx);
            if (dec == null) {
                openClip();
                return true;
            }
            if (!exDone) {
                int ii = dec.dequeueInputBuffer(0);
                if (ii >= 0) {
                    ByteBuffer ib = dec.getInputBuffer(ii);
                    int n = ex.readSampleData(ib, 0);
                    long ts = n < 0 ? -1 : ex.getSampleTime();
                    if (n < 0 || (ci.clip.endUs >= 0 && ts > ci.clip.endUs + 500000L)) {
                        dec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                        exDone = true;
                    } else {
                        dec.queueInputBuffer(ii, 0, n, ts, 0);
                        ex.advance();
                    }
                    did = true;
                }
            }
            int oi = dec.dequeueOutputBuffer(dinfo, 1000);
            if (oi >= 0) {
                did = true;
                long pts = dinfo.presentationTimeUs;
                boolean eos = (dinfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                boolean after = ci.clip.endUs >= 0 && pts >= ci.clip.endUs;
                boolean wanted = dinfo.size > 0 && pts >= Math.max(0, ci.clip.startUs) && !after;
                if (job.exactSound && (job.speed == 1f || job.holdFirstPicture) && dinfo.size > 0 && ci.clip.startUs > 0 && ci.fps > 0
                        && pts < ci.clip.startUs && ci.clip.startUs - pts < (long) (1000000L / ci.fps) - 1000) {
                    wanted = true;
                    pts = ci.clip.startUs;
                }
                if (wanted && job.maxFps > 0 && lastOutUs >= 0
                        && (EditMath.mapTimeUs(pts, ci.clip.startUs, offsetsUs[clipIdx], job.speed) * job.maxFps + 500000) / 1000000
                        <= (lastOutUs * job.maxFps + 500000) / 1000000) {
                    wanted = false;
                }
                if (wanted && job.speed > 1f && lastOutUs >= 0
                        && EditMath.mapTimeUs(pts, ci.clip.startUs, offsetsUs[clipIdx], job.speed) - lastOutUs < 16000) {
                    wanted = false;
                }
                if (wanted && job.maxFps > 0 && lastOutUs >= 0) {
                    long step = 1000000L / job.maxFps;
                    long next = EditMath.mapTimeUs(pts, ci.clip.startUs, offsetsUs[clipIdx], job.speed);
                    while (lastOutUs + step < next - step / 2) {
                        drainEncoder();
                        lastOutUs += step;
                        gl.draw(lastOutUs * 1000L);
                        outPtsUs = lastOutUs;
                        drainEncoder();
                    }
                }
                if (wanted) {
                    dec.releaseOutputBuffer(oi, true);
                    gl.awaitFrame(5000);
                    long out = EditMath.mapTimeUs(pts, ci.clip.startUs, offsetsUs[clipIdx], job.speed);
                    if (out <= lastOutUs) out = lastOutUs + 1;
                    drainEncoder();
                    gl.draw(out * 1000L);
                    lastOutUs = out;
                    outPtsUs = out;
                    drainEncoder();
                } else {
                    dec.releaseOutputBuffer(oi, false);
                }
                if (eos || after) {
                    closeClip();
                    clipIdx++;
                }
            }
            return did;
        }

        @Override public void release() {
            closeClip();
            if (enc != null) {
                try {
                    enc.stop();
                } catch (Throwable ignored) {
                }
                try {
                    enc.release();
                } catch (Throwable ignored) {
                }
                enc = null;
            }
            if (gl != null) {
                gl.release();
                gl = null;
            }
            if (encInput != null) {
                try {
                    encInput.release();
                } catch (Throwable ignored) {
                }
                encInput = null;
            }
        }
    }

    private static boolean canCopyIntoMp4(String mime) {
        if (mime == null) return false;
        String m = mime.toLowerCase(Locale.ROOT);
        return m.equals("video/avc") || m.equals("video/hevc") || m.equals("video/mp4v-es") || m.equals("video/3gpp");
    }

    private static boolean copyPicture(Context ctx, ClipInfo ci, File out, AtomicBoolean cancel, Progress progress) throws Exception {
        if (!canCopyIntoMp4(ci.videoMime)) return false;
        MediaExtractor ex = new MediaExtractor();
        MediaMuxer mux = null;
        boolean started = false;
        try {
            ex.setDataSource(ctx, ci.clip.uri, null);
            ex.selectTrack(ci.videoIndex);
            MediaFormat f = ex.getTrackFormat(ci.videoIndex);
            mux = new MediaMuxer(out.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            if (ci.rotation != 0) mux.setOrientationHint(ci.rotation);
            int t;
            try {
                t = mux.addTrack(f);
            } catch (Throwable e) {
                Logger.log("Editor: the picture cannot be copied, it will be saved again", e);
                return false;
            }
            mux.start();
            started = true;
            int size = f.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE) ? Math.max(f.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE), 1 << 20) : 8 << 20;
            ByteBuffer buf = ByteBuffer.allocate(size);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            int lastPct = -1;
            long first = -1;
            while (true) {
                if (cancel.get()) throw new CancelledException();
                buf.clear();
                int n = ex.readSampleData(buf, 0);
                if (n < 0) break;
                long ts = ex.getSampleTime();
                if (first < 0) first = ts;
                info.set(0, n, Math.max(0, ts - Math.max(0, first)),
                        (ex.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0 ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0);
                mux.writeSampleData(t, buf, info);
                ex.advance();
                if (progress != null && ci.durationUs > 0) {
                    int pct = (int) Math.min(99, ts * 100L / ci.durationUs);
                    if (pct != lastPct) {
                        lastPct = pct;
                        progress.onProgress(pct);
                    }
                }
            }
            mux.stop();
            started = false;
            if (progress != null) progress.onProgress(100);
            return true;
        } finally {
            if (mux != null) {
                try {
                    if (started) mux.stop();
                } catch (Throwable ignored) {
                }
                try {
                    mux.release();
                } catch (Throwable ignored) {
                }
            }
            ex.release();
        }
    }

    public static void run(Context ctx, Job job, File out, AtomicBoolean cancel, Progress progress) throws Exception {
        boolean ok = false;
        try {
            runInternal(ctx, job, out, cancel, progress);
            ok = true;
        } finally {
            if (!ok) out.delete();
        }
    }

    public static final class NoSpaceException extends IOException {
        NoSpaceException(String message) {
            super(message);
        }
    }

    private static void checkSpace(File out, long bitsPerSecond, long lengthUs) throws NoSpaceException {
        long needed = EditMath.bytesNeeded(bitsPerSecond, lengthUs);
        File dir = out.getParentFile();
        if (needed == 0 || dir == null) return;
        long free = dir.getUsableSpace();
        if (free > 0 && free < needed) {
            throw new NoSpaceException("Not enough free space. About " + (needed >> 20) + " MB is needed and "
                    + (free >> 20) + " MB is free. Free some space and try again.");
        }
    }

    private static void runInternal(Context ctx, Job job, File out, AtomicBoolean cancel, Progress progress) throws Exception {
        if (job.clips.isEmpty()) throw new IOException("Nothing to save");
        if (job.speed < 0.1f || job.speed > 10f) throw new IOException("This speed is not possible");
        List<ClipInfo> infos = new ArrayList<ClipInfo>();
        for (Clip c : job.clips) infos.add(probe(ctx, c));
        ClipInfo first = infos.get(0);
        boolean useVideo = job.video && first.videoIndex >= 0;
        if (useVideo) {
            for (ClipInfo ci : infos) {
                if (ci.videoIndex < 0) throw new IOException("One of the chosen files has no picture");
            }
        }
        if (job.audio && job.skipBadSound) for (ClipInfo ci : infos) {
            if (ci.audioIndex >= 0 && !canDecodeSound(ctx, ci)) {
                ci.audioIndex = -1;
                job.soundLeftOut = true;
            }
        }
        boolean useAudio = false;
        if (job.audio) for (ClipInfo ci : infos) if (ci.audioIndex >= 0) useAudio = true;
        if (!useVideo && !useAudio) throw new IOException("This file has no picture or sound that can be saved");
        Logger.log("Editor job: " + job.clips.size() + " clip(s), video=" + useVideo + ", audio=" + useAudio
                + ", speed=" + job.speed + ", maxShortSide=" + job.maxShortSide + ", videoBitrate=" + job.videoBitrate);

        if (useVideo && !useAudio && job.copyVideo && job.speed == 1f && job.clips.size() == 1 && !job.changesPicture()
                && job.clips.get(0).startUs <= 0 && job.clips.get(0).endUs < 0) {
            checkSpace(out, first.videoBps, first.durationUs);
            if (copyPicture(ctx, first, out, cancel, progress)) return;
            out.delete();
        }

        long[] spans = new long[infos.size()];
        for (int i = 0; i < spans.length; i++) {
            ClipInfo ci = infos.get(i);
            spans[i] = EditMath.clipSpanUs(ci.clip.startUs, ci.clip.endUs, ci.durationUs);
            if (useVideo && spans[i] <= 0 && i < spans.length - 1) {
                throw new IOException("The length of one of the files is not known, so they cannot be joined");
            }
        }
        long[] offsets = EditMath.outputOffsetsUs(spans, job.speed);
        long totalOut = EditMath.totalOutputUs(spans, job.speed);
        job.madeLengthUs = totalOut;

        MediaMuxer mux = null;
        MuxSink sink = null;
        List<Stage> stages = new ArrayList<Stage>();
        boolean muxStartedOk = false;
        try {
            mux = new MediaMuxer(out.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            sink = new MuxSink(mux, (useVideo ? 1 : 0) + (useAudio ? 1 : 0));
            if (useVideo) {
                VideoStage picture = new VideoStage(ctx, job, infos, offsets, sink);
                stages.add(picture);
                if (!picture.bake && first.rotation != 0) mux.setOrientationHint(first.rotation);
                checkSpace(out, picture.targetBitrate + (useAudio ? 192000L : 0L), totalOut);
            }
            if (useAudio) stages.add(new AudioStage(ctx, job, infos, useVideo ? offsets : null, sink, cancel));

            long lastActivity = System.currentTimeMillis();
            int lastPct = -1;
            while (true) {
                if (cancel.get()) throw new CancelledException();
                Stage next = null;
                for (Stage s : stages) {
                    if (s.finished()) continue;
                    if (next == null || s.outPtsUs() < next.outPtsUs()) next = s;
                }
                if (next == null) break;
                boolean did = next.step();
                if (!did) {
                    for (Stage s : stages) if (s != next && !s.finished()) did |= s.step();
                }
                if (did) {
                    lastActivity = System.currentTimeMillis();
                } else {
                    if (System.currentTimeMillis() - lastActivity > 60000) throw new IOException("The phone's codec stopped answering");
                    try {
                        Thread.sleep(3);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new CancelledException();
                    }
                }
                if (progress != null && totalOut > 0) {
                    long at = Long.MAX_VALUE;
                    for (Stage s : stages) at = Math.min(at, s.finished() ? totalOut : s.outPtsUs());
                    int pct = (int) Math.max(0, Math.min(99, at * 100L / totalOut));
                    if (pct != lastPct) {
                        lastPct = pct;
                        progress.onProgress(pct);
                    }
                }
            }
            if (!sink.started) throw new IOException("Nothing could be saved");
            long endUs = sink.firstVideoUs + job.fixedLengthUs;
            if (job.fixedLengthUs > 0 && sink.videoTrack >= 0 && endUs > sink.lastVideoUs) {
                MediaCodec.BufferInfo end = new MediaCodec.BufferInfo();
                end.set(0, 0, endUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                mux.writeSampleData(sink.videoTrack, ByteBuffer.allocate(1), end);
            }
            mux.stop();
            muxStartedOk = true;
            if (progress != null) progress.onProgress(100);
        } finally {
            for (Stage s : stages) {
                try {
                    s.release();
                } catch (Throwable ignored) {
                }
            }
            if (mux != null) {
                try {
                    if (sink != null && sink.started && !muxStartedOk) mux.stop();
                } catch (Throwable ignored) {
                }
                try {
                    mux.release();
                } catch (Throwable ignored) {
                }
            }
        }
    }
}
