package com.wajeeh.filemanager;

public class StepTimeTests {
    static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    static void exactParts() throws Exception {
        for (int rate : new int[]{44100, 48000, 22050}) {
            java.io.File full = java.io.File.createTempFile("full", ".wav");
            java.io.File out = java.io.File.createTempFile("part", ".wav");
            java.io.FileOutputStream os = new java.io.FileOutputStream(full);
            os.write(com.wajeeh.fmedit.PcmCutter.wavHeader(rate, 2, rate * 4L * 10));
            os.write(new byte[rate * 4 * 10]);
            os.close();
            long partUs = 2500000, from = SplitPlan.wavFrame(1, partUs, rate);
            WavParts.write(full, out, from, SplitPlan.wavFrame(2, partUs, rate) - from, rate, 2);
            check(WavParts.info(full)[2] == rate * 10L && WavParts.info(out)[2] == rate * 5L / 2);
            full.delete();
            out.delete();
        }
        java.io.File a = java.io.File.createTempFile("src", ".wav"), b = java.io.File.createTempFile("fine", ".wav");
        java.io.FileOutputStream os = new java.io.FileOutputStream(a);
        os.write(com.wajeeh.fmedit.PcmCutter.wavHeader(44100, 2, 44100 * 4 * 6));
        os.write(new byte[44100 * 4 * 6]);
        os.close();
        check(!WavParts.fits(2517000, 44100) && WavParts.fits(2517000, 48000));
        check(WavParts.toFineRate(a, b, new java.util.concurrent.atomic.AtomicBoolean()));
        check(WavParts.info(b)[2] == 6 * 48000 && SplitPlan.wavFrame(1, 2517000, 48000) == 2517 * 48);
        a.delete();
        b.delete();
        java.io.File w = java.io.File.createTempFile("trim", ".wav");
        for (long ms : new long[]{2517, 1000, 3333}) {
            os = new java.io.FileOutputStream(w);
            int frames = (int) ((ms * 44100 + 500) / 1000);
            os.write(com.wajeeh.fmedit.PcmCutter.wavHeader(44100, 2, frames * 4));
            os.write(new byte[frames * 4]);
            os.close();
            WavParts.exactLength(w, ms, new java.util.concurrent.atomic.AtomicBoolean());
            long[] i = WavParts.info(w);
            check(i[2] * 1000 == ms * i[0] && w.length() == 44 + i[2] * 4);
        }
        // a source that ends early must fail, not be filled with silence
        os = new java.io.FileOutputStream(w);
        os.write(com.wajeeh.fmedit.PcmCutter.wavHeader(48000, 1, 96000));
        os.write(new byte[96000]);
        os.close();
        java.util.concurrent.atomic.AtomicBoolean no = new java.util.concurrent.atomic.AtomicBoolean();
        boolean failed = false;
        try {
            WavParts.fit(w, 1050, false, 1, no);
        } catch (java.io.IOException expected) {
            failed = true;
        }
        check(failed && WavParts.info(w)[2] == 48000);
        check(!WavParts.fit(w, 1050, true, 1, no) && WavParts.info(w)[2] == 48000);
        // every rate and many lengths, with the rounding of the cut points
        for (int rate : new int[]{8000, 11025, 16000, 22050, 32000, 44100, 48000, 96000}) {
            for (long ms : new long[]{1, 7, 999, 1001, 2517}) {
                int frames = (int) ((ms * rate + 500) / 1000);
                os = new java.io.FileOutputStream(w);
                os.write(com.wajeeh.fmedit.PcmCutter.wavHeader(rate, 2, frames * 4));
                os.write(new byte[frames * 4]);
                os.close();
                check(WavParts.fit(w, ms, false, 1, no));
                long[] i = WavParts.info(w);
                check(i[2] * 1000 == ms * i[0]);
            }
        }
        w.delete();
        for (int rate : new int[]{8000, 22050, 44100, 48000}) {   // sound of a video, block by block
            long startUs = 1001000, endUs = 3518000, kept = 0;
            for (long at = 0; at < rate * 5L; at += 1024) {
                int[] c = com.wajeeh.fmedit.PcmCutter.window(at * 1000000L / rate, startUs, endUs, rate, 1024);
                kept += Math.max(0, c[1] - c[0]);
            }
            check(kept == (endUs * rate + 500000) / 1000000 - (startUs * rate + 500000) / 1000000);
        }
        System.out.println("Exact WAV part tests passed");
    }

    public static void main(String[] args) throws Exception {
        exactParts();
        long v = 7253;
        for (int i = 1; i <= 4; i++) {
            v = StepTime.move(v, StepTime.ms(0, 1), 1, 0, 600000);
            check(v == 7253 + i * 60000L);   // minutes never change the milliseconds
        }
        check(StepTime.ms(1, 60) == 60000 && StepTime.ms(2, 1000) == 1000);
        check(StepTime.move(500, 1000, -1, 0, 9000) == 0);
        check(StepTime.move(8500, 1000, 1, 0, 9000) == 9000);
        TrimTimeline t = new TrimTimeline(90000);
        check(t.remove(10000, 70000) && t.length() == 30000 && t.toSource(10000) == 70000);
        for (int mask = 1; mask < 8; mask++) {   // every combination of the three Auto Trim units
            boolean[] on = {(mask & 1) != 0, (mask & 2) != 0, (mask & 4) != 0};
            long[] n = {on[0] ? 2 : 0, on[1] ? 30 : 0, on[2] ? 250 : 0};
            long want = (on[0] ? 120000 : 0) + (on[1] ? 30000 : 0) + (on[2] ? 250 : 0);
            check(SplitPlan.partLengthUs(n[0], n[1], n[2]) == want * 1000);
            String log = SplitPlan.selection(on, n);
            check(log.contains("Minutes") == on[0] && log.contains("Milliseconds") == on[2]);
            System.out.println(log + " -> " + SplitPlan.breakdown(want * 1000));
        }
        System.out.println("StepTime tests passed");
    }
}
