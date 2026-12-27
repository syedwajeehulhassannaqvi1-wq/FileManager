package com.wajeeh.filemanager;

import java.util.Random;

public class SplitTests {

    static int passed = 0;

    static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
        passed++;
    }

    static final long S = 1000000L, P = SplitPlan.PART_US;

    public static void main(String[] args) {
        check(SplitPlan.evenStarts(10 * S, P).length == 1, "short");
        check(SplitPlan.evenStarts(90 * S, P).length == 1, "exactly 90");
        check(SplitPlan.evenStarts(90 * S + 20000, P).length == 2, "tiny rest is its own part");
        check(SplitPlan.evenStarts(180 * S + 1, P).length == 3, "even one microsecond is kept");
        check(SplitPlan.evenStarts(180 * S, P).length == 2, "no empty part");
        check(SplitPlan.evenStarts(91 * S, P).length == 2, "91");
        check(SplitPlan.evenStarts(3 * 3600 * S, P).length == 120, "three hours");

        long[] keys = new long[400];
        for (int i = 0; i < keys.length; i++) keys[i] = i * S;
        long[] exact = SplitPlan.exactKeyStarts(keys, 400 * S, P);
        check(exact.length == 5 && exact[1] == 90 * S && exact[4] == 360 * S, "copy when cuts are exact");
        for (int i = 0; i < keys.length; i++) keys[i] = i * 4 * S;
        check(SplitPlan.exactKeyStarts(keys, 1600 * S, P) == null, "no key picture at 90 s: save again");
        Random r = new Random(1);
        for (int run = 0; run < 2000; run++) {
            long length = 1 + (long) (r.nextDouble() * 4 * 3600 * S);
            long[] st = SplitPlan.evenStarts(length, P);
            for (int i = 0; i + 1 < st.length; i++) check(st[i + 1] - st[i] == P, "exactly 90 s");
            long last = length - st[st.length - 1];
            check(last > 0 && last <= P, "the rest");
        }

        long[] slides = SplitPlan.slideStarts(100 * S, 7);
        check(slides[0] == 0 && slides[7] == 100 * S, "pictures cover the whole sound");
        for (int i = 0; i < 7; i++) check(slides[i + 1] > slides[i], "every picture is shown");

        for (int size : new int[]{0, 1, 10, 30}) {
            int next = 0;
            while (next < 121) {
                int end = SplitPlan.batchEnd(next, size, 121);
                check(end > next && end <= 121, "batch");
                next = end;   // the next group starts where this one ended: nothing skipped, nothing twice
            }
            check(next == 121, "all shared");
        }
        check(SplitPlan.partNumber(SplitPlan.partName("a - Part 9", 12, ".mp4")) == 12, "number");
        check(SplitPlan.partNumber(SplitPlan.partName("x", 1234, ".mp3")) == 1234, "big number");
        check(SplitPlan.partNumber("x.mp4") == -1, "not a part");
        check(SplitPlan.clock(3725 * S).equals("1:02:05"), "clock");
        autoTrimTime();
        System.out.println("SplitTests passed " + passed);
    }

    /** Auto Trim: the chosen time (every mix of the three units) and the calculator. */
    static void autoTrimTime() {
        final int M = SplitPlan.MINUTE, SEC = SplitPlan.SECOND, MS = SplitPlan.MILLISECOND;
        check(SplitPlan.unitValue(M, "1") == 1 && SplitPlan.unitValue(M, " 30 ") == 30, "minute limits");
        check(SplitPlan.unitValue(M, "0") == -1 && SplitPlan.unitValue(M, "31") == -1, "outside minutes");
        check(SplitPlan.unitValue(SEC, "90") == 90 && SplitPlan.unitValue(MS, "500") == 500, "seconds, ms");
        check(SplitPlan.unitValue(SEC, "") == -1 && SplitPlan.unitValue(SEC, "1.5") == -1
                && SplitPlan.unitValue(SEC, "-3") == -1 && SplitPlan.unitValue(MS, "99999999999") == -1, "bad text");
        check(SplitPlan.unitValue(SEC, "\u06f9\u06f0") == 90, "Urdu digits");

        // each unit alone and every combination
        long[] value = {2, 30, 250};
        long[] each = {120 * S, 30 * S, 250000};
        for (int mask = 1; mask < 8; mask++) {
            long got = SplitPlan.partLengthUs((mask & 1) != 0 ? value[0] : 0, (mask & 2) != 0 ? value[1] : 0,
                    (mask & 4) != 0 ? value[2] : 0);
            long want = 0;
            for (int u = 0; u < 3; u++) if ((mask & (1 << u)) != 0) want += each[u];
            check(got == want, "units " + mask);
        }

        check(SplitPlan.fullParts(1800 * S, 90 * S) == 20 && SplitPlan.restUs(1800 * S, 90 * S) == 0, "30 min / 90 s");
        check(SplitPlan.fullParts(1800 * S, 7 * 60 * S) == 4 && SplitPlan.restUs(1800 * S, 7 * 60 * S) == 120 * S,
                "30 min / 7 min");
        check(SplitPlan.words(3723004000L).equals("1 hour 2 minutes 3 seconds 4 milliseconds"), "words");
        check(SplitPlan.words(400).equals("less than 1 millisecond"), "tiny words");
        check(SplitPlan.snap(180 * S + 400, 90 * S) == 180 * S, "clock rounding");
        check(SplitPlan.snap(180 * S + 1000, 90 * S) == 180 * S + 1000, "a real millisecond is kept");
        check(SplitPlan.snap(400, 90 * S) == 400, "a tiny file is not snapped to nothing");
        check(SplitPlan.snap(180 * S - 400, 90 * S) == 180 * S, "rounding just under a whole part");
        check(SplitPlan.snap(180 * S - 1000, 90 * S) == 180 * S - 1000, "a real millisecond short is kept");

        Random r = new Random(7);
        for (int run = 0; run < 20000; run++) {
            long part = SplitPlan.partLengthUs(r.nextInt(3), r.nextInt(120), 100 + r.nextInt(5000));
            long total = 1 + (long) (r.nextDouble() * 5 * 3600 * S);
            long full = SplitPlan.fullParts(total, part), rest = SplitPlan.restUs(total, part);
            check(full * part + rest == total && rest >= 0 && rest < part, "calculator");
            long last = SplitPlan.partEnd(0, full - 1 < 0 ? 0 : full - 1, part, total);
            if (rest == 0 && full > 0) check(last == Long.MAX_VALUE, "last part runs to the end");
            else check(last == (full == 0 ? part : full * part), "last full part ends at its boundary");
        }
        // WAV: the parts follow each other sample for sample, and the calculator agrees with the samples
        for (int rate : new int[]{8000, 11025, 22050, 44100, 48000}) {
            for (long part : new long[]{100000L, 101000L, 1234000L, 90 * S}) {
                for (int i = 1; i < 200; i++) {
                    long frames = SplitPlan.wavFrame(i, part, rate);
                    check(frames > SplitPlan.wavFrame(i - 1, part, rate), "grows");
                    check(SplitPlan.fullParts(frames * S / rate, part) == i, "exactly i full parts");
                    check(Math.abs(frames * 1e6 / rate - i * (double) part) <= 1e6 / rate, "within one sample");
                }
            }
        }
    }
}
