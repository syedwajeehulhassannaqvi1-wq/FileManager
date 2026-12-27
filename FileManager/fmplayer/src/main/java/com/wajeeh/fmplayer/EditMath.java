package com.wajeeh.fmplayer;

/** The calculations of the video editor: output size, bitrate and the new time of every picture. No Android classes. */
public final class EditMath {

    private EditMath() {
    }

    /**
     * Size of the new video. Only makes the video smaller (never bigger): when the short side is more than
     * maxShortSide the picture is scaled so that the short side fits. Always an even number (video needs that).
     * maxShortSide 0 keeps the size.
     */
    public static int[] outputSize(int w, int h, int maxShortSide) {
        int ow = w, oh = h;
        int small = Math.min(w, h);
        if (maxShortSide > 0 && small > maxShortSide) {
            double f = maxShortSide / (double) small;
            ow = (int) Math.round(w * f / 2.0) * 2;
            oh = (int) Math.round(h * f / 2.0) * 2;
        } else {
            ow = w & ~1;
            oh = h & ~1;
        }
        return new int[]{Math.max(2, ow), Math.max(2, oh)};
    }

    /** Some video encoders only take sizes that are a multiple of 16. Rounds to the nearest one (at least 16). */
    public static int[] align16(int[] size) {
        return new int[]{Math.max(16, (size[0] + 8) / 16 * 16), Math.max(16, (size[1] + 8) / 16 * 16)};
    }

    /**
     * Bitrate of the new video when the user did not choose one: about the bitrate of the old video, or a size based
     * guess when it is not known. A video that was made with the newer H.265 needs more bits in H.264 for the same quality.
     */
    public static int suggestVideoBitrate(long sourceBps, boolean sourceIsHevcLike, int w, int h, float fps) {
        double b;
        if (sourceBps > 0) {
            b = sourceBps;
            if (sourceIsHevcLike) b = b * 1.5;
        } else {
            b = w * (double) h * Math.max(1f, fps) * 0.1;
        }
        if (b < 500000) b = 500000;
        if (b > 40000000) b = 40000000;
        return (int) b;
    }

    /** Length of the used part of one clip, in microseconds. end < 0 = to the end of the file (total). 0 if unknown. */
    public static long clipSpanUs(long startUs, long endUs, long totalUs) {
        long s = Math.max(0, startUs);
        long e;
        if (endUs >= 0) e = totalUs > 0 ? Math.min(endUs, totalUs) : endUs;
        else e = totalUs;
        return Math.max(0, e - s);
    }

    /** Start time of every clip in the new file (clips are put one after the other). */
    public static long[] outputOffsetsUs(long[] spansUs, float speed) {
        long[] r = new long[spansUs.length];
        long acc = 0;
        for (int i = 0; i < spansUs.length; i++) {
            r[i] = acc;
            acc += (long) (spansUs[i] / (double) speed);
        }
        return r;
    }

    public static long totalOutputUs(long[] spansUs, float speed) {
        long acc = 0;
        for (long s : spansUs) acc += (long) (s / (double) speed);
        return acc;
    }

    /** Time of a picture or sound sample from the old file in the new file. */
    public static long mapTimeUs(long sourceUs, long clipStartUs, long clipOffsetOutUs, float speed) {
        return clipOffsetOutUs + (long) ((sourceUs - Math.max(0, clipStartUs)) / (double) speed);
    }

    /**
     * A size-reducing bitrate is never more than the old video already uses, so "compress" cannot make the file
     * bigger. sourceBps 0 = not known.
     */
    public static int cappedBitrate(int wanted, long sourceBps) {
        if (sourceBps <= 0 || sourceBps >= wanted) return wanted;
        return (int) Math.max(150000, sourceBps);
    }

    /** Silent sound frames needed so that the sound of a clip starts together with its picture. */
    public static long silenceFrames(long clipOffsetOutUs, long framesSoFar, int rate) {
        return Math.max(0, clipOffsetOutUs * rate / 1000000L - framesSoFar);
    }

    /** Expected size in bytes of a new file, with a tenth extra and 10 MB to be safe. 0 = cannot be told. */
    public static long bytesNeeded(long bitsPerSecond, long lengthUs) {
        if (bitsPerSecond <= 0 || lengthUs <= 0) return 0;
        double bytes = bitsPerSecond / 8.0 * (lengthUs / 1000000.0);
        return (long) (bytes * 1.1) + 10L * 1024 * 1024;
    }
}
