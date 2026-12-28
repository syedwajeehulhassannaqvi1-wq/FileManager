package com.wajeeh.filemanager;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.media.MediaMuxer;
import android.net.Uri;
import android.os.Build;

import com.wajeeh.fmedit.MediaTranscoder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Cuts a whole file into parts of the chosen length, in order, with nothing left out and nothing twice. Picture and
 * sound are copied as they are whenever Android can write that format; only otherwise they are saved again.
 */
final class MediaSplitter {

    interface Progress {
        void onProgress(int percent);

        /** The file has been measured: its exact length. */
        void onPlan(long totalUs, long partUs);

        /** Part number (from 1) is being made now. */
        void onPart(int number);

        /** All full parts are made. True: also make the shorter rest. Waits for the person's answer. */
        boolean keepRest(long restUs) throws MediaTranscoder.CancelledException;
    }

    /** The format cannot be copied: the parts must be saved again. */
    private static final class CannotCopy extends Exception {
        private static final long serialVersionUID = 1L;
    }

    private final Context ctx;
    private final Uri uri;
    private final File dir;
    private final String base;
    private final AtomicBoolean cancel;
    private final Progress progress;
    private final long partUs;
    private int lastPct = -1;
    /** Where the first part starts, and how much there is to cut from there. */
    private long originUs, totalUs;
    /** The person's answer about the rest, or null while not asked. */
    private Boolean rest;
    /** Where picture and sound really start and end (microseconds), found by reading every sample. */
    private long videoFirstUs, videoLastUs, videoEndUs, audioFirstUs, audioEndUs, frameUs = 33000;
    /** Something the person should be told after the parts are made, or null. */
    String note;

    MediaSplitter(Context ctx, Uri uri, File dir, String base, AtomicBoolean cancel, long partUs,
            Progress progress) {
        this.partUs = partUs;
        this.ctx = ctx;
        this.uri = uri;
        this.dir = dir;
        this.base = base;
        this.cancel = cancel;
        this.progress = progress;
    }

    /** Cut at the exact time: sound alone becomes WAV, video is saved again and given the exact length. */
    boolean exact = false;

    /** Writes the parts into dir. Call from a background thread. */
    void split(boolean wantVideo) throws Exception {
        MediaExtractor v = new MediaExtractor();
        MediaExtractor a = new MediaExtractor();
        try {
            v.setDataSource(ctx, uri, null);
            a.setDataSource(ctx, uri, null);
            int vi = wantVideo ? track(v, "video/") : -1;
            int ai = track(a, "audio/");
            if (vi < 0 && ai < 0) throw new IOException("This file has no picture or sound that can be read");
            long length = 0;
            MediaFormat vf = null, af = null;
            if (vi >= 0) {
                vf = v.getTrackFormat(vi);
                v.selectTrack(vi);
                length = duration(vf);
            }
            if (ai >= 0) {
                af = a.getTrackFormat(ai);
                a.selectTrack(ai);
                length = Math.max(length, duration(af));
            }
            if (vf != null) {
                long[] t = scan(v);
                videoFirstUs = t[0];
                videoLastUs = t[1];
                frameUs = t[2] > 0 ? t[2] : 33000;
                videoEndUs = videoLastUs + frameUs;
            }
            if (af != null) {
                long[] t = scan(a);
                audioFirstUs = t[0];
                audioEndUs = t[1] < 0 ? 0 : t[1] + (t[2] > 0 ? t[2] : 23000);
            }
            if (exact && vf == null && af != null && !isWav(af)) {
                exactSound();
                return;
            }
            // the length written in a file can be wrong (VBR MP3): trust where the samples really end
            long real = Math.max(videoEndUs, audioEndUs);
            if (real > 0) length = real;
            else if (length <= 0) length = retrieverLength();
            if (length <= 0) throw new IOException("The length of this file cannot be read");
            originUs = Long.MAX_VALUE;
            if (vf != null) originUs = videoFirstUs;
            if (af != null) originUs = Math.min(originUs, audioFirstUs);
            originUs = Math.max(0, originUs == Long.MAX_VALUE ? 0 : originUs);
            // WAV: count the samples themselves, so the calculation is exact
            if (vf == null && isWav(af)) length = originUs + wavLength(a, af);
            if (length <= originUs) throw new IOException("The length of this file cannot be read");
            // WAV is cut by its samples, so its length is not rounded to whole parts
            totalUs = vf == null && isWav(af) ? length - originUs : SplitPlan.snap(length - originUs, partUs);
            if (SplitPlan.fullParts(totalUs, partUs) >= SplitPlan.MAX_PARTS) {
                throw new IOException("This time would make more than " + SplitPlan.MAX_PARTS
                        + " parts. Choose a longer time");
            }
            progress.onPlan(totalUs, partUs);
            try {
                if (vf != null) {
                    if (exact) throw new CannotCopy();   // copied pictures cannot start and end anywhere
                    copy(v, vf, a, af, length);
                }
                else copySound(a, af, length);
            } catch (CannotCopy e) {
                Logger.log("Auto Trim: cutting exactly, the parts are saved again");
                clear();
                encode(vf != null, length, af);
            }
            long left = SplitPlan.restUs(totalUs, partUs);
            if (rest == null && left > 0 && SplitPlan.fullParts(totalUs, partUs) > 0) {
                // no sound frame or picture begins after the last full part: there is nothing to make alone
                addNote("The last " + SplitPlan.words(left) + " are inside the last part.");
            }
        } finally {
            v.release();
            a.release();
        }
    }

    private void exactSound() throws Exception {
        File full = new File(dir, ".full.wav"), fine = new File(dir, ".fine.wav");
        try {
            java.util.List<long[]> all = new java.util.ArrayList<long[]>();
            all.add(new long[]{0, Long.MAX_VALUE});
            com.wajeeh.fmedit.WavTrim.run(ctx, uri, all, full, cancel, new MediaTranscoder.Progress() {
                @Override public void onProgress(int p) {
                    progress.onProgress(p / 2);
                }
            });
            long[] info = WavParts.info(full);
            File from48 = full;
            if (!WavParts.fits(partUs, info[0])) {
                // the chosen time falls between two samples at this rate
                if (!WavParts.toFineRate(full, fine, cancel)) throw new MediaTranscoder.CancelledException();
                full.delete();
                from48 = fine;
                info = WavParts.info(fine);
            }
            int rate = (int) info[0], channels = (int) info[1];
            long frames = info[2];
            // counted from the samples themselves: no rounding to whole parts, or a part would be longer or shorter
            totalUs = frames * 1000000L / rate;
            com.wajeeh.filemanager.Logger.log("Auto Trim: decoded " + frames + " samples at " + rate + " Hz, each part "
                    + (partUs * rate / 1000000L) + " samples");
            long count = SplitPlan.fullParts(totalUs, partUs) + (SplitPlan.restUs(totalUs, partUs) > 0 ? 1 : 0);
            if (count > SplitPlan.MAX_PARTS) {
                throw new IOException("This time would make more than " + SplitPlan.MAX_PARTS
                        + " parts. Choose a longer time");
            }
            progress.onPlan(totalUs, partUs);
            for (int i = 0; i < count; i++) {
                if (cancel.get()) throw new MediaTranscoder.CancelledException();
                if (!wanted(i)) return;
                progress.onPart(i + 1);
                long from = SplitPlan.wavFrame(i, partUs, rate);
                long to = i + 1 == count ? frames : SplitPlan.wavFrame(i + 1, partUs, rate);
                File made = part(i + 1, ".wav");
                WavParts.write(from48, made, from, to - from, rate, channels);
                // every part is counted again after writing
                long wrote = WavParts.info(made)[2];
                if (wrote != to - from || (i + 1 < count && wrote * 1000000L != partUs * rate)) {
                    made.delete();
                    throw new IOException("Part " + (i + 1) + " has " + wrote + " samples, which is not the chosen time");
                }
                com.wajeeh.filemanager.Logger.log("Auto Trim sound check " + made.getName() + ": " + wrote
                        + " samples at " + rate + " Hz, chosen part " + (partUs * rate / 1000000.0));
                progress.onProgress((int) (50 + 50 * (i + 1) / count));
            }
        } finally {
            full.delete();
            fine.delete();
        }
    }

    /**
     * Sets the length of a saved part. First the way that lets the phone drop the encoder's silence at the
     * start and at the end; when the decoded sound is then not exact, the file is put back and the simple way
     * is used. False when the sound is still not exactly the target.
     */
    private boolean setExactLength(File part, long targetUs, int delay, boolean heard) throws IOException {
        File spare = new File(dir, ".spare");
        try {
            if (heard && delay >= 0 && dir.getUsableSpace() > part.length() * 2) {
                copyFile(part, spare);
                try {
                    Mp4Length.setGapless(part, targetUs, delay);
                    if (soundIsExact(part, targetUs)) return true;
                } catch (IOException e) {
                    com.wajeeh.filemanager.Logger.log("Auto Trim: first way of setting the length failed", e);
                }
                copyFile(spare, part);
            }
            Mp4Length.set(part, targetUs, delay);
            return !heard || soundIsExact(part, targetUs);
        } finally {
            spare.delete();
        }
    }

    private static void copyFile(File from, File to) throws IOException {
        java.io.InputStream in = new java.io.FileInputStream(from);
        try {
            FileOutputStream os = new FileOutputStream(to);
            try {
                byte[] buf = new byte[65536];
                for (int n; (n = in.read(buf)) > 0; ) os.write(buf, 0, n);
            } finally {
                os.close();
            }
        } finally {
            in.close();
        }
    }

    /** Decodes the sound of a saved part on this phone and compares its samples with the chosen time. */
    private boolean soundIsExact(File part, long targetUs) {
        File check = new File(dir, ".check.wav");
        try {
            java.util.List<long[]> all = new java.util.ArrayList<long[]>();
            all.add(new long[]{0, Long.MAX_VALUE});
            com.wajeeh.fmedit.WavTrim.run(ctx, android.net.Uri.fromFile(part), all, check, cancel,
                    new MediaTranscoder.Progress() {
                        @Override public void onProgress(int p) {
                        }
                    });
            long[] i = WavParts.info(check);
            com.wajeeh.filemanager.Logger.log("Auto Trim sound check " + part.getName() + ": " + i[2]
                    + " samples at " + i[0] + " Hz, wanted " + (targetUs * i[0] / 1000000.0));
            // a time between two samples cannot be stored: less than one sample is the closest possible
            return Math.abs(i[2] * 1000000L - targetUs * i[0]) < 1000000L;
        } catch (Exception e) {
            com.wajeeh.filemanager.Logger.log("Auto Trim: the sound of a part could not be checked", e);
            return false;
        } finally {
            check.delete();
        }
    }

    private void addNote(String text) {
        note = note == null ? text : note + " " + text;
    }

    /** True when part number index (from 0) may be made: every full part, and the rest if the person wants it. */
    private boolean wanted(long index) throws MediaTranscoder.CancelledException {
        long full = SplitPlan.fullParts(totalUs, partUs);
        // with no full part at all the whole file is the only part: there is nothing to ask
        if (index < full || full == 0) return true;
        long left = SplitPlan.restUs(totalUs, partUs);
        if (left == 0) return true;
        if (rest == null) rest = progress.keepRest(left);
        if (cancel.get()) throw new MediaTranscoder.CancelledException();
        return rest;
    }

    private static boolean isWav(MediaFormat f) {
        return f != null && "audio/raw".equals(f.getString(MediaFormat.KEY_MIME))
                && (!f.containsKey(MediaFormat.KEY_PCM_ENCODING)
                || f.getInteger(MediaFormat.KEY_PCM_ENCODING) == 2);   // 2 = 16 bit
    }

    /** The exact length of a WAV file: all its sound is read once. */
    private long wavLength(MediaExtractor a, MediaFormat f) throws MediaTranscoder.CancelledException {
        int rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE);
        int frame = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT) * 2;
        ByteBuffer buf = buffer(f, 1 << 20);
        long bytes = 0;
        int size;
        while ((size = a.readSampleData(buf, 0)) >= 0) {
            if (cancel.get()) throw new MediaTranscoder.CancelledException();
            bytes += size;
            if (!a.advance()) break;
        }
        a.seekTo(0, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
        return bytes / frame * 1000000L / rate;
    }

    /** {first sample time, last sample time (-1 if none), length of the last sample or 0}. */
    private long[] scan(MediaExtractor ex) throws MediaTranscoder.CancelledException {
        long first = Long.MAX_VALUE, last = -1, before = -1, t;
        while ((t = ex.getSampleTime()) != -1) {
            if (cancel.get()) throw new MediaTranscoder.CancelledException();
            first = Math.min(first, t);
            // the two latest times (pictures are not always stored in the order in which they are shown)
            if (t > last) {
                before = last;
                last = t;
            } else if (t < last && t > before) {
                before = t;
            }
            if (!ex.advance()) break;
        }
        ex.seekTo(0, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
        long gap = before >= 0 ? Math.min(200000, last - before) : 0;
        return new long[]{first == Long.MAX_VALUE ? 0 : first, last, gap};
    }

    private static int track(MediaExtractor ex, String prefix) {
        for (int i = 0; i < ex.getTrackCount(); i++) {
            String m = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
            if (m != null && m.startsWith(prefix)) return i;
        }
        return -1;
    }

    private static long duration(MediaFormat f) {
        return f.containsKey(MediaFormat.KEY_DURATION) ? f.getLong(MediaFormat.KEY_DURATION) : 0;
    }

    private long retrieverLength() {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(ctx, uri);
            return Long.parseLong(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)) * 1000L;
        } catch (Throwable t) {
            return 0;
        } finally {
            release(r);
        }
    }

    private int rotation() {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(ctx, uri);
            return Integer.parseInt(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION));
        } catch (Throwable t) {
            return 0;
        } finally {
            release(r);
        }
    }

    private static void release(MediaMetadataRetriever r) {
        try {
            r.release();
        } catch (Throwable ignored) {
            // nothing to do
        }
    }

    private void step(long doneUs, long lengthUs) throws MediaTranscoder.CancelledException {
        if (cancel.get()) throw new MediaTranscoder.CancelledException();
        int p = (int) Math.max(0, Math.min(99, doneUs * 100 / lengthUs));
        if (p != lastPct) {
            lastPct = p;
            progress.onProgress(p);
        }
    }

    private void clear() {
        File[] fs = dir.listFiles();
        if (fs != null) for (File f : fs) f.delete();
    }

    private File part(int number, String ext) {
        return new File(dir, SplitPlan.partName(base, number, ext));
    }

    private static ByteBuffer buffer(MediaFormat f, int minimum) {
        int n = f.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE) ? f.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) : 0;
        return ByteBuffer.allocate(Math.max(n, minimum));
    }

    private static void sample(MediaExtractor ex, ByteBuffer buf, int size, long timeUs, MediaMuxer mux, int track) {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        boolean key = (ex.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0;
        info.set(0, size, timeUs, key ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0);
        mux.writeSampleData(track, buf, info);
    }

    /** Video: picture and sound copied together. */
    private void copy(MediaExtractor v, MediaFormat vf, MediaExtractor a, MediaFormat af, long length)
            throws Exception {
        String vm = vf.getString(MediaFormat.KEY_MIME);
        String am = af == null ? null : af.getString(MediaFormat.KEY_MIME);
        boolean webm = vm.equals("video/x-vnd.on2.vp8") || vm.equals("video/x-vnd.on2.vp9");
        boolean mp4 = vm.equals("video/avc") || vm.equals("video/hevc") || vm.equals("video/mp4v-es")
                || vm.equals("video/3gpp");
        if (webm) {
            if (am != null && !am.equals("audio/vorbis") && !am.equals("audio/opus")) throw new CannotCopy();
        } else if (!mp4 || (am != null && !am.equals("audio/mp4a-latm") && !am.equals("audio/3gpp")
                && !am.equals("audio/amr-wb"))) {
            throw new CannotCopy();
        }

        // first pass: where the key pictures are
        List<Long> keys = new ArrayList<Long>();
        long t;
        while ((t = v.getSampleTime()) != -1) {
            if (cancel.get()) throw new MediaTranscoder.CancelledException();
            if ((v.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                    && (keys.isEmpty() || t > keys.get(keys.size() - 1))) keys.add(t);
            if (!v.advance()) break;
        }
        if (keys.isEmpty()) throw new CannotCopy();
        long[] k = new long[keys.size()];
        for (int i = 0; i < k.length; i++) k[i] = keys.get(i);
        // the parts are counted from the first picture; a video whose clocks do not fit is saved again
        if (Math.abs(k[0] - originUs) > 50000) throw new CannotCopy();
        long[] starts = SplitPlan.exactKeyStarts(k, videoLastUs + 1 - k[0], partUs);
        if (starts == null) throw new CannotCopy();
        v.seekTo(0, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);

        ByteBuffer vb = buffer(vf, 16 << 20);
        ByteBuffer ab = af == null ? null : buffer(af, 1 << 18);
        int turn = rotation();
        // sound that goes on after the last picture part becomes its own short sound part
        long soundTail = k[0] + starts.length * partUs;
        if (af == null || audioEndUs <= soundTail) soundTail = Long.MAX_VALUE;
        for (int n = 0; n < starts.length; n++) {
            if (!wanted(n)) return;
            progress.onPart(n + 1);
            long next = n + 1 < starts.length ? starts[n + 1] : soundTail;
            // nothing left over: the last full part goes on to the very end
            boolean toEnd = SplitPlan.partEnd(originUs, n, partUs, totalUs) == Long.MAX_VALUE;
            if (toEnd) next = Long.MAX_VALUE;
            long zero = starts[n];
            if (n == 0 && af != null && a.getSampleTime() != -1) zero = Math.min(zero, a.getSampleTime());
            MediaMuxer mux = new MediaMuxer(part(n + 1, webm ? ".webm" : ".mp4").getAbsolutePath(),
                    webm ? MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM : MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            try {
                int vt, at = -1;
                try {
                    if (turn != 0 && !webm) mux.setOrientationHint(turn);
                    vt = mux.addTrack(vf);
                    if (af != null) at = mux.addTrack(af);
                    mux.start();
                } catch (RuntimeException e) {
                    throw new CannotCopy();
                }
                int pictures = 0;
                long lastPicture = 0;
                while (true) {
                    long vTime = v.getSampleTime();
                    boolean hasV = vTime != -1 && !(vTime >= next
                            && (v.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0);
                    long aTime = af == null ? -1 : a.getSampleTime();
                    boolean hasA = af != null && aTime != -1 && aTime < next;
                    if (!hasV && !hasA) break;
                    if (hasV && (!hasA || vTime <= aTime)) {
                        int size = v.readSampleData(vb, 0);
                        // pictures that belong before this key picture cannot be shown in this part
                        if (size > 0 && vTime >= zero) {
                            sample(v, vb, size, vTime - zero, mux, vt);
                            pictures++;
                            lastPicture = vTime - zero;
                        }
                        v.advance();
                        step(vTime, length);
                    } else {
                        int size = a.readSampleData(ab, 0);
                        if (size > 0) sample(a, ab, size, Math.max(0, aTime - zero), mux, at);
                        a.advance();
                    }
                }
                // a part with one single picture still needs a length
                if (pictures == 1 && !webm) endMark(mux, vt, lastPicture + frameUs);
                mux.stop();
            } finally {
                mux.release();
            }
            if (toEnd) return;
        }
        if (soundTail != Long.MAX_VALUE && a.getSampleTime() != -1) {
            writeSound(a, af, webm ? MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM
                    : MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4, webm ? ".webm" : ".m4a",
                    buffer(af, 1 << 20), starts.length + 1, length);
        }
    }

    private static void endMark(MediaMuxer mux, int track, long timeUs) {
        MediaCodec.BufferInfo end = new MediaCodec.BufferInfo();
        end.set(0, 0, timeUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
        try {
            mux.writeSampleData(track, ByteBuffer.allocate(1), end);
        } catch (RuntimeException e) {
            Logger.log("Auto Trim: the length of a tiny part could not be set", e);
        }
    }

    /** Sound only. MP3 frames and WAV samples are written by our own code, the rest by Android's writer. */
    private void copySound(MediaExtractor a, MediaFormat f, long length) throws Exception {
        String mime = f.getString(MediaFormat.KEY_MIME);
        boolean mp3 = mime.equals("audio/mpeg");
        boolean wav = isWav(f);
        String ext;
        int format = -1;
        if (mp3) ext = ".mp3";
        else if (wav) ext = ".wav";
        else if (mime.equals("audio/mp4a-latm") || mime.equals("audio/3gpp") || mime.equals("audio/amr-wb")) {
            ext = ".m4a";
            format = MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4;
        } else if (mime.equals("audio/opus") && Build.VERSION.SDK_INT >= 29) {
            ext = ".ogg";
            format = MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG;
        } else if (mime.equals("audio/vorbis")) {
            ext = ".webm";
            format = MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM;
        } else throw new CannotCopy();

        ByteBuffer buf = buffer(f, 1 << 20);
        if (wav) {
            copyWav(a, f, buf, length);
            return;
        }
        writeSound(a, f, format, ext, buf, 1, length);
    }

    /** Copies the rest of the sound into parts of the chosen length, numbered from number on. */
    private void writeSound(MediaExtractor a, MediaFormat f, int format, String ext, ByteBuffer buf, int number,
            long length) throws Exception {
        long next = number - 1;
        while (a.getSampleTime() != -1) {
            long zero = a.getSampleTime();
            // the cuts are at fixed places counted from the start, so small differences never add up
            long index = Math.max(next, Math.max(0, zero - originUs) / partUs);
            if (!wanted(index)) return;
            progress.onPart(number);
            long end = SplitPlan.partEnd(originUs, index, partUs, totalUs);
            next = index + 1;
            File out = part(number, ext);
            MediaMuxer mux = null;
            FileOutputStream os = null;
            try {
                int track = -1;
                if (format >= 0) {
                    try {
                        mux = new MediaMuxer(out.getAbsolutePath(), format);
                        track = mux.addTrack(f);
                        mux.start();
                    } catch (RuntimeException e) {
                        throw new CannotCopy();
                    }
                } else {
                    os = new FileOutputStream(out);
                }
                long time, lastRel = 0;
                int samples = 0;
                while ((time = a.getSampleTime()) != -1 && time < end) {
                    int size = a.readSampleData(buf, 0);
                    if (size < 0) break;
                    if (mux != null) sample(a, buf, size, Math.max(0, time - zero), mux, track);
                    else os.write(buf.array(), buf.arrayOffset(), size);
                    samples++;
                    lastRel = Math.max(0, time - zero);
                    a.advance();
                    step(time, length);
                }
                if (mux != null) {
                    if (samples == 1 && format == MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4) {
                        endMark(mux, track, lastRel + 23000);
                    }
                    mux.stop();
                }
            } finally {
                if (mux != null) mux.release();
                if (os != null) os.close();
            }
            number++;
        }
    }

    /** WAV is cut at the exact byte, so every full part has exactly the chosen length. */
    private void copyWav(MediaExtractor a, MediaFormat f, ByteBuffer buf, long length) throws Exception {
        int rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE);
        int channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
        int number = 0;
        long room = 0;
        FileOutputStream os = null;
        File out = null;
        try {
            long time;
            while ((time = a.getSampleTime()) != -1) {
                int size = a.readSampleData(buf, 0);
                if (size < 0) break;
                int done = 0;
                while (done < size) {
                    if (room == 0) {
                        if (os != null) {
                            os.close();
                            os = null;
                            wavHeader(out, rate, channels);
                        }
                        if (!wanted(number)) return;
                        progress.onPart(number + 1);
                        room = SplitPlan.partEnd(0, number, partUs, totalUs) == Long.MAX_VALUE ? Long.MAX_VALUE
                                : (SplitPlan.wavFrame(number + 1, partUs, rate)
                                - SplitPlan.wavFrame(number, partUs, rate)) * channels * 2;
                        number++;
                        out = part(number, ".wav");
                        os = new FileOutputStream(out);
                        os.write(new byte[44]);
                    }
                    int n = (int) Math.min(room, size - done);
                    os.write(buf.array(), buf.arrayOffset() + done, n);
                    done += n;
                    room -= n;
                }
                a.advance();
                step(time, length);
            }
        } finally {
            if (os != null) os.close();
        }
        // after "return" above the last file already has its header
        if (out != null) wavHeader(out, rate, channels);
    }

    private static void wavHeader(File file, int rate, int channels) throws IOException {
        RandomAccessFile r = new RandomAccessFile(file, "rw");
        try {
            int data = (int) (r.length() - 44);
            ByteBuffer h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
            h.put("RIFF".getBytes("US-ASCII")).putInt(36 + data).put("WAVEfmt ".getBytes("US-ASCII"));
            h.putInt(16).putShort((short) 1).putShort((short) channels).putInt(rate);
            h.putInt(rate * channels * 2).putShort((short) (channels * 2)).putShort((short) 16);
            h.put("data".getBytes("US-ASCII")).putInt(data);
            r.write(h.array());
            com.wajeeh.filemanager.Logger.log("Auto Trim sound check " + file.getName() + ": "
                    + (data / (channels * 2)) + " samples at " + rate + " Hz");
        } finally {
            r.close();
        }
    }

    /** Exact cuts: our own editor engine saves every part, at a high bitrate. */
    private void encode(boolean video, final long length, MediaFormat sound) throws Exception {
        long[] starts = SplitPlan.evenStarts(totalUs, partUs);
        for (int i = 0; i < starts.length; i++) starts[i] += originUs;
        int count = starts.length;
        boolean smaller = false;
        for (int i = 0; i < count; i++) {
            step(starts[i], length);
            if (!wanted(i)) break;
            progress.onPart(i + 1);
            final long from = starts[i];
            boolean last = i + 1 == count;
            final long span = (last ? length : starts[i + 1]) - from;
            boolean picture = video && from <= videoLastUs;
            MediaTranscoder.Job job = new MediaTranscoder.Job();
            job.video = picture;
            job.audio = sound != null && from < audioEndUs;
            job.clips.add(new MediaTranscoder.Clip(uri, from, last ? -1 : starts[i + 1]));
            job.bitrateFactor = 1.25f;
            job.audioRate = 48000;   // every millisecond is a whole number of samples
            if (picture) job.fixedLengthUs = span;
            job.exactSound = video;   // sample-exact sound cuts and the right first picture
            if (sound != null && sound.containsKey(MediaFormat.KEY_SAMPLE_RATE)
                    && sound.getInteger(MediaFormat.KEY_SAMPLE_RATE) >= 32000) {
                boolean mono = sound.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
                        && sound.getInteger(MediaFormat.KEY_CHANNEL_COUNT) == 1;
                job.audioBitrate = mono ? 160000 : 256000;
            }
            if (smaller) job.maxShortSide = 1080;
            File out = part(i + 1, picture ? ".mp4" : ".m4a");
            MediaTranscoder.Progress shown = new MediaTranscoder.Progress() {
                        @Override public void onProgress(int p) {
                            int all = (int) Math.min(99, (from + span * p / 100) * 100 / length);
                            if (all != lastPct) {
                                lastPct = all;
                                progress.onProgress(all);
                            }
                        }
                    };
            try {
                try {
                    MediaTranscoder.run(ctx, job, out, cancel, shown);
                } catch (RuntimeException e) {
                    // usually the video encoder of the phone refusing a very big picture
                    if (!picture || smaller || cancel.get()) throw e;
                    Logger.log("Auto Trim: full size refused, using 1080", e);
                    smaller = true;
                    addNote("This phone could not save the full picture size, so some parts are 1080p.");
                    job.maxShortSide = 1080;
                    MediaTranscoder.run(ctx, job, out, cancel, shown);
                }
                {
                    try {
                        int delay = com.wajeeh.fmedit.AacDelay.of(job);
                        if (delay < 0) {
                            Logger.log("Auto Trim: the encoder silence could not be measured");
                            addNote("The silence made by this phone could not be measured for part " + (i + 1) + ".");
                        }
                        long target = Math.abs(span - partUs) < 1000 ? partUs : span;
                        boolean heard = job.audio && job.madeSoundEncoder() != null;
                        if (!setExactLength(out, target, delay, heard)) {
                            addNote("The sound of part " + (i + 1) + " is not exactly the chosen time on this "
                                    + "phone. Details are in the log.");
                        }
                    } catch (IOException e) {
                        Logger.log("Auto Trim: exact length could not be set", e);
                        addNote("The exact length could not be set for part " + (i + 1) + ".");
                    }
                }
            } catch (Exception e) {
                // a rest too tiny for the phone's encoder stays on the part before it: nothing is lost
                if (cancel.get() || !last || i == 0 || span >= 500000) throw e;
                Logger.log("Auto Trim: the last few milliseconds are kept on the part before", e);
                addNote("The last few milliseconds are inside the last part.");
                out.delete();
                count--;
                part(i, ".mp4").delete();
                part(i, ".m4a").delete();
                i -= 2;   // make the part before again, now up to the very end
            }
        }
    }
}
