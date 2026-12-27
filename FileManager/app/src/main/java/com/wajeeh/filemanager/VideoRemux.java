package com.wajeeh.filemanager;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.media.MediaMuxer;
import android.net.Uri;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Puts a new sound track under the original picture of a video. The picture is copied as it is (no new
 * compression), so it is fast and the picture quality does not change.
 */
final class VideoRemux {

    private VideoRemux() {
    }

    interface Progress {
        void onProgress(int percent);
    }

    private static int findTrack(MediaExtractor ex, String prefix) {
        for (int i = 0; i < ex.getTrackCount(); i++) {
            String mime = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith(prefix)) return i;
        }
        return -1;
    }

    /**
     * A picture can only be cut where a key picture is. This returns the time of the key picture at or before
     * startUs (0 when startUs is not set), so that the sound can start at the same time.
     */
    static long keyFrameBefore(Context ctx, Uri uri, long startUs) throws IOException {
        if (startUs <= 0) return 0;
        MediaExtractor ex = new MediaExtractor();
        try {
            ex.setDataSource(ctx, uri, null);
            int vt = findTrack(ex, "video/");
            if (vt < 0) return 0;
            ex.selectTrack(vt);
            ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            long t = ex.getSampleTime();
            return t < 0 ? 0 : t;
        } finally {
            ex.release();
        }
    }

    private static int rotationOf(Context ctx, Uri uri) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(ctx, uri);
            String v = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
            return v == null ? 0 : Integer.parseInt(v.trim());
        } catch (Throwable t) {
            return 0;
        } finally {
            try {
                r.release();
            } catch (Throwable ignored) {
            }
        }
    }

    private static int flags(MediaExtractor ex) {
        return (ex.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0 ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
    }

    private static int bufferSize(MediaFormat f, int minimum) {
        int n = f.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE) ? f.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) : 0;
        return Math.max(n, minimum);
    }

    /**
     * Writes out = the picture of videoSrc (from the key picture at startUs, up to endUs) + the sound of the file audio.
     * The sound must already start at the same moment as the picture.
     */
    static void mux(Context ctx, Uri videoSrc, File audio, File out, long startUs, long endUs,
                    AtomicBoolean cancel, Progress progress) throws Exception {
        MediaExtractor v = new MediaExtractor();
        MediaExtractor a = new MediaExtractor();
        MediaMuxer mux = null;
        boolean started = false;
        try {
            v.setDataSource(ctx, videoSrc, null);
            int vi = findTrack(v, "video/");
            if (vi < 0) throw new IOException("There is no picture in this file");
            MediaFormat vf = v.getTrackFormat(vi);
            v.selectTrack(vi);
            if (startUs > 0) v.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            long base = startUs > 0 ? Math.max(0, v.getSampleTime()) : 0;

            a.setDataSource(audio.getAbsolutePath());
            int ai = findTrack(a, "audio/");
            if (ai < 0) throw new IOException("There is no sound to add");
            MediaFormat af = a.getTrackFormat(ai);
            a.selectTrack(ai);

            long span = (endUs >= 0 ? endUs : (vf.containsKey(MediaFormat.KEY_DURATION)
                    ? vf.getLong(MediaFormat.KEY_DURATION) : 0)) - base;

            mux = new MediaMuxer(out.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int rotation = rotationOf(ctx, videoSrc);
            if (rotation != 0) mux.setOrientationHint(rotation);
            int vTrack = mux.addTrack(vf);
            int aTrack = mux.addTrack(af);
            mux.start();
            started = true;

            ByteBuffer vb = ByteBuffer.allocate(bufferSize(vf, 4 << 20));
            ByteBuffer ab = ByteBuffer.allocate(bufferSize(af, 1 << 18));
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long vt = v.getSampleTime();
            long at = a.getSampleTime();
            boolean vDone = vt < 0 || (endUs >= 0 && vt > endUs);
            boolean aDone = at < 0;
            int lastPct = -1;
            while (!vDone || !aDone) {
                if (cancel != null && cancel.get()) throw new IOException("Cancelled");
                boolean takeVideo = !vDone && (aDone || (vt - base) <= at);
                if (takeVideo) {
                    vb.clear();
                    int n = v.readSampleData(vb, 0);
                    if (n < 0) {
                        vDone = true;
                    } else {
                        long ts = vt - base;
                        if (ts >= 0) {   // pictures before the first key picture are left out
                            info.set(0, n, ts, flags(v));
                            mux.writeSampleData(vTrack, vb, info);
                        }
                        v.advance();
                        vt = v.getSampleTime();
                        if (vt < 0 || (endUs >= 0 && vt > endUs)) vDone = true;
                        if (progress != null && span > 0 && vt >= 0) {
                            int pct = (int) Math.min(100, Math.max(0, (vt - base) * 100L / span));
                            if (pct != lastPct) {
                                lastPct = pct;
                                progress.onProgress(pct);
                            }
                        }
                    }
                } else {
                    ab.clear();
                    int n = a.readSampleData(ab, 0);
                    if (n < 0) {
                        aDone = true;
                    } else {
                        info.set(0, n, at, flags(a));
                        mux.writeSampleData(aTrack, ab, info);
                        a.advance();
                        at = a.getSampleTime();
                        if (at < 0) aDone = true;
                    }
                }
            }
            mux.stop();
            started = false;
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
            v.release();
            a.release();
        }
    }
}
