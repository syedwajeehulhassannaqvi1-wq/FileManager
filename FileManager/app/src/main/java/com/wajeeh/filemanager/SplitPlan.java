package com.wajeeh.filemanager;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** The arithmetic of Auto Trim, sharing and picture videos. No Android classes (tested on a computer). */
final class SplitPlan {

    static final long PART_US = 90L * 1000000L;
    private SplitPlan() {
    }

    // ------------------------------------------------------------------ the time the person chooses

    static final int MINUTE = 0, SECOND = 1, MILLISECOND = 2;
    static final String[] UNIT_NAMES = {"Minute", "Second", "Millisecond"};
    /** Lowest and highest number of each unit. */
    static final long[] UNIT_MIN = {1, 1, 1};
    static final long[] UNIT_MAX = {30, 1800, 1800000};
    private static final long[] UNIT_US = {60000000L, 1000000L, 1000L};
    /** A part shorter than this cannot be saved reliably by a phone. */
    static final long MIN_PART_US = 100000L;
    static final int MAX_PARTS = 1000;

    /** The number typed for a unit, or -1 when it is empty, not a whole number or outside the limits. */
    static long unitValue(int unit, String text) {
        if (text == null) return -1;
        String t = text.trim();
        if (t.length() == 0 || t.length() > 9) return -1;
        long v = 0;
        for (int i = 0; i < t.length(); i++) {
            int d = Character.digit(t.charAt(i), 10);   // also Urdu and Arabic digits
            if (d < 0) return -1;
            v = v * 10 + d;
        }
        return v < UNIT_MIN[unit] || v > UNIT_MAX[unit] ? -1 : v;
    }

    /** The chosen units added together. A unit that is not chosen (0) adds nothing. */
    static long partLengthUs(long minutes, long seconds, long milliseconds) {
        return minutes * UNIT_US[MINUTE] + seconds * UNIT_US[SECOND] + milliseconds * UNIT_US[MILLISECOND];
    }

    /** A length as minutes, seconds and milliseconds, for the log. */
    static String breakdown(long us) {
        long ms = (us + 500) / 1000;
        return (ms / 60000) + " min " + (ms / 1000 % 60) + " sec " + (ms % 1000) + " ms (total " + ms + " ms)";
    }

    /** Which units were chosen and their numbers, for the log. A unit that is not chosen is not named. */
    static String selection(boolean[] chosen, long[] values) {
        StringBuilder names = new StringBuilder(), numbers = new StringBuilder();
        int count = 0;
        for (int u = 0; u < 3; u++) {
            if (!chosen[u]) continue;
            count++;
            if (names.length() > 0) {
                names.append(" + ");
                numbers.append(", ");
            }
            names.append(UNIT_NAMES[u]).append('s');
            numbers.append(UNIT_NAMES[u]).append("s = ").append(values[u]);
        }
        return (count == 1 ? "Only " : "") + names + " [" + numbers + "]";
    }

    /**
     * Less than one millisecond over or under a whole number of parts is only rounding of the file's clock:
     * the length then counts as that whole number.
     */
    static long snap(long totalUs, long partUs) {
        long rest = totalUs % partUs;
        if (totalUs > partUs && rest < 1000) return totalUs - rest;
        return rest > 0 && partUs - rest < 1000 ? totalUs + (partUs - rest) : totalUs;
    }

    static long fullParts(long totalUs, long partUs) {
        return totalUs / partUs;
    }

    static long restUs(long totalUs, long partUs) {
        return totalUs % partUs;
    }

    /**
     * Where part number index (from 0) of a copied file ends. When nothing is left over, the last full part
     * takes everything up to the very end, so no extra scrap part appears.
     */
    static long partEnd(long originUs, long index, long partUs, long totalUs) {
        if (totalUs % partUs == 0 && index >= totalUs / partUs - 1) return Long.MAX_VALUE;
        return originUs + (index + 1) * partUs;
    }

    /** The first sound frame of WAV part number index (from 0). */
    static long wavFrame(long index, long partUs, int rate) {
        return (index * partUs * rate + 999999L) / 1000000L;
    }

    /** "1 hour 2 minutes 3 seconds 4 milliseconds", for people and screen readers. */
    static String words(long us) {
        long ms = (us + 500) / 1000;
        if (ms == 0) return us > 0 ? "less than 1 millisecond" : "0 seconds";
        StringBuilder b = new StringBuilder();
        word(b, ms / 3600000, "hour");
        word(b, ms / 60000 % 60, "minute");
        word(b, ms / 1000 % 60, "second");
        word(b, ms % 1000, "millisecond");
        return b.toString();
    }

    private static void word(StringBuilder b, long n, String unit) {
        if (n == 0) return;
        if (b.length() > 0) b.append(' ');
        b.append(n).append(' ').append(unit);
        if (n != 1) b.append('s');
    }

    /** The calculation, said in one piece. */
    static String calculation(long totalUs, long partUs) {
        long full = fullParts(totalUs, partUs), rest = restUs(totalUs, partUs);
        String s = "File length: " + words(totalUs) + ". Each part: " + words(partUs) + ". Full parts: " + full + ". ";
        return s + (rest == 0 ? "Nothing is left over." : "Left over at the end: " + words(rest) + ".");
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
