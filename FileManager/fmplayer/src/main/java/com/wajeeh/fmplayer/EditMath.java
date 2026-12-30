package com.wajeeh.fmplayer;

public final class EditMath {
    private EditMath() {
    }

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

    public static int[] align16(int[] size) {
        return new int[]{Math.max(16, (size[0] + 8) / 16 * 16), Math.max(16, (size[1] + 8) / 16 * 16)};
    }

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

    public static long clipSpanUs(long startUs, long endUs, long totalUs) {
        long s = Math.max(0, startUs);
        long e;
        if (endUs >= 0) e = totalUs > 0 ? Math.min(endUs, totalUs) : endUs;
        else e = totalUs;
        return Math.max(0, e - s);
    }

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

    public static long mapTimeUs(long sourceUs, long clipStartUs, long clipOffsetOutUs, float speed) {
        return clipOffsetOutUs + (long) ((sourceUs - Math.max(0, clipStartUs)) / (double) speed);
    }

    public static int cappedBitrate(int wanted, long sourceBps) {
        if (sourceBps <= 0 || sourceBps >= wanted) return wanted;
        return (int) Math.max(150000, sourceBps);
    }

    public static long silenceFrames(long clipOffsetOutUs, long framesSoFar, int rate) {
        return Math.max(0, clipOffsetOutUs * rate / 1000000L - framesSoFar);
    }

    public static long bytesNeeded(long bitsPerSecond, long lengthUs) {
        if (bitsPerSecond <= 0 || lengthUs <= 0) return 0;
        double bytes = bitsPerSecond / 8.0 * (lengthUs / 1000000.0);
        return (long) (bytes * 1.1) + 10L * 1024 * 1024;
    }
}
