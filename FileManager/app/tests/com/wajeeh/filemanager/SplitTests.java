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
        System.out.println("SplitTests passed " + passed);
    }
}
