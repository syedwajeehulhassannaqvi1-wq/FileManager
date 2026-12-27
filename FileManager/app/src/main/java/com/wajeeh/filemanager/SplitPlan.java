package com.wajeeh.filemanager;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** The arithmetic of Auto Trim, sharing and picture videos. No Android classes (tested on a computer). */
final class SplitPlan {

    static final long PART_US = 90L * 1000000L;
    private SplitPlan() {
    }

    /**
     * The key pictures to cut at when a video can be copied AND every part is still exactly partUs long:
     * there must be a key picture (within a millisecond) at every boundary. Otherwise null.
     */
    static long[] exactKeyStarts(long[] keysUs, long lengthUs, long partUs) {
        if (keysUs.length == 0) return null;
        long[] even = evenStarts(lengthUs, partUs);
        long[] r = new long[even.length];
        r[0] = keysUs[0];
        for (int i = 1; i < even.length; i++) {
            long want = keysUs[0] + even[i];
            int at = java.util.Arrays.binarySearch(keysUs, want);
            if (at < 0) at = -at - 1;
            if (at < keysUs.length && keysUs[at] - want <= 1000) r[i] = keysUs[at];
            else if (at > 0 && want - keysUs[at - 1] <= 1000) r[i] = keysUs[at - 1];
            else return null;
        }
        return r;
    }

    /** Parts of exactly partUs; any rest, even a few milliseconds, is one more short part. */
    static long[] evenStarts(long lengthUs, long partUs) {
        int n = (int) Math.max(1, (lengthUs + partUs - 1) / partUs);
        long[] r = new long[n];
        for (int i = 0; i < n; i++) r[i] = i * partUs;
        return r;
    }

    /** Picture i of count is shown from element i to element i + 1. All pictures get the same time. */
    static long[] slideStarts(long lengthUs, int count) {
        long[] r = new long[count + 1];
        for (int i = 0; i <= count; i++) r[i] = lengthUs * i / count;
        return r;
    }

    /** The end (not included) of the group of parts that starts at next. size <= 0 means all the rest. */
    static int batchEnd(int next, int size, int total) {
        if (size <= 0) return total;
        return Math.min(total, next + size);
    }

    static String partName(String base, int number, String ext) {
        return base + " - Part " + String.format(Locale.US, "%03d", number) + ext;
    }

    /** The number after " - Part " in a file name, or -1. */
    static int partNumber(String name) {
        int i = name.lastIndexOf(" - Part ");
        int dot = name.lastIndexOf('.');
        if (i < 0 || dot < i + 8) return -1;
        try {
            return Integer.parseInt(name.substring(i + 8, dot));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    static String clock(long us) {
        long s = us / 1000000L;
        if (s >= 3600) return String.format(Locale.US, "%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60);
        return String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }
}
