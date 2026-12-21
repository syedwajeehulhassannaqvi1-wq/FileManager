package com.wajeeh.fmplayer;

import java.util.Random;

/** Tests of the editor calculations, channel conversion and the resampler. Run with run_tests.sh. */
public class EditTests {

    static int checks = 0, failures = 0;

    static void check(boolean ok, String what) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("  FAIL: " + what);
        }
    }

    public static void main(String[] args) {
        sizes();
        bitrates();
        timeline();
        channels();
        resampler();
        System.out.println("Editor tests: " + checks + " checks, " + failures + " failures");
        if (failures > 0) System.exit(1);
    }

    static boolean eq(int[] a, int w, int h) {
        return a[0] == w && a[1] == h;
    }

    static void sizes() {
        // the same numbers as the old editor gave for the three sizes of "Reduce video size"
        check(eq(EditMath.outputSize(1920, 1080, 360), 640, 360), "1080p to 360p");
        check(eq(EditMath.outputSize(1920, 1080, 480), 854, 480), "1080p to 480p (854 is even)");
        check(eq(EditMath.outputSize(1920, 1080, 720), 1280, 720), "1080p to 720p");
        check(eq(EditMath.outputSize(1080, 1920, 720), 720, 1280), "vertical video");
        check(eq(EditMath.outputSize(640, 360, 720), 640, 360), "small video is never made bigger");
        check(eq(EditMath.outputSize(720, 720, 720), 720, 720), "short side equal to the target stays");
        check(eq(EditMath.outputSize(1281, 721, 0), 1280, 720), "no change: odd numbers become even");
        check(eq(EditMath.outputSize(3840, 2160, 480), 854, 480), "4K to 480p");
        check(eq(EditMath.outputSize(1, 1, 0), 2, 2), "tiny");
        for (int w = 100; w < 4200; w += 37) {
            for (int h = 100; h < 4200; h += 53) {
                int[] s = EditMath.outputSize(w, h, 360);
                if (s[0] % 2 != 0 || s[1] % 2 != 0 || s[0] < 2 || s[1] < 2) {
                    check(false, "even size for " + w + "x" + h);
                    return;
                }
                if (Math.min(w, h) > 360) {
                    double ar = w / (double) h, nar = s[0] / (double) s[1];
                    if (Math.abs(ar - nar) / ar > 0.02) {
                        check(false, "aspect ratio kept for " + w + "x" + h + " got " + s[0] + "x" + s[1]);
                        return;
                    }
                }
            }
        }
        check(true, "sizes are even and keep the shape");
        check(eq(EditMath.align16(new int[]{854, 480}), 848, 480), "align16 854x480");
        check(eq(EditMath.align16(new int[]{640, 360}), 640, 368), "align16 640x360 (360 is 22.5 x 16, rounds to 368)");
        check(eq(EditMath.align16(new int[]{2, 2}), 16, 16), "align16 minimum");
    }

    static void bitrates() {
        check(EditMath.suggestVideoBitrate(4000000, false, 1920, 1080, 30) == 4000000, "bitrate follows the source");
        check(EditMath.suggestVideoBitrate(4000000, true, 1920, 1080, 30) == 6000000, "H.265 source gets 1.5 times");
        check(EditMath.suggestVideoBitrate(0, false, 1280, 720, 30) == (int) (1280 * 720 * 30 * 0.1), "no source bitrate: size based");
        check(EditMath.suggestVideoBitrate(100, false, 1280, 720, 30) == 500000, "minimum");
        check(EditMath.suggestVideoBitrate(900000000L, false, 1280, 720, 30) == 40000000, "maximum");
    }

    static void timeline() {
        check(EditMath.clipSpanUs(0, -1, 10000000) == 10000000, "whole file");
        check(EditMath.clipSpanUs(2000000, 5000000, 10000000) == 3000000, "part");
        check(EditMath.clipSpanUs(2000000, -1, 10000000) == 8000000, "from a time to the end");
        check(EditMath.clipSpanUs(-5, 4000000, 10000000) == 4000000, "negative start");
        check(EditMath.clipSpanUs(0, 99000000, 10000000) == 10000000, "end after the file is cut to the file");
        check(EditMath.clipSpanUs(5000000, 2000000, 10000000) == 0, "end before start");
        check(EditMath.clipSpanUs(0, -1, 0) == 0, "unknown length");

        // "Delete between markers": the part before and the part after
        long[] spans = {4000000, 6000000};
        long[] off = EditMath.outputOffsetsUs(spans, 1f);
        check(off[0] == 0 && off[1] == 4000000, "offsets of two clips");
        check(EditMath.totalOutputUs(spans, 1f) == 10000000, "total of two clips");
        long[] off2 = EditMath.outputOffsetsUs(spans, 2f);
        check(off2[0] == 0 && off2[1] == 2000000 && EditMath.totalOutputUs(spans, 2f) == 5000000, "double speed halves the times");
        long[] off3 = EditMath.outputOffsetsUs(spans, 0.5f);
        check(off3[1] == 8000000 && EditMath.totalOutputUs(spans, 0.5f) == 20000000, "half speed doubles the times");

        check(EditMath.mapTimeUs(7000000, 5000000, 4000000, 1f) == 6000000, "second clip, picture 2 s after its start");
        check(EditMath.mapTimeUs(7000000, 5000000, 4000000, 2f) == 5000000, "same at double speed");
        check(EditMath.mapTimeUs(0, 0, 0, 1f) == 0, "first picture");
        check(EditMath.mapTimeUs(1000, -1, 0, 1f) == 1000, "negative start is zero");

        // pictures of the whole file at double speed: strictly increasing and half as far apart
        long prev = -1;
        boolean ok = true;
        for (long t = 0; t < 10000000; t += 33333) {
            long m = EditMath.mapTimeUs(t, 0, 0, 2f);
            if (m <= prev) ok = false;
            prev = m;
        }
        check(ok, "mapped times keep increasing");
    }

    static short[] sine(int sr, int ch, double f, double amp, double sec) {
        int n = (int) (sr * sec);
        short[] d = new short[n * ch];
        for (int i = 0; i < n; i++) {
            short v = (short) Math.round(amp * Math.sin(2 * Math.PI * f * i / sr));
            for (int c = 0; c < ch; c++) d[i * ch + c] = v;
        }
        return d;
    }

    static double rms(short[] d, int from, int to, int ch) {
        double s = 0;
        for (int i = from; i < to; i++) s += (double) d[i * ch] * d[i * ch];
        return Math.sqrt(s / Math.max(1, to - from));
    }

    static void channels() {
        short[] mono = {100, 200, 300};
        short[] st = new short[6];
        FmAudioConvert.channels(mono, 0, 3, 1, 2, st, 0);
        check(st[0] == 100 && st[1] == 100 && st[4] == 300 && st[5] == 300, "mono to stereo");
        short[] two = {100, 300, -50, 50, 7, 9};
        short[] m = new short[3];
        FmAudioConvert.channels(two, 0, 3, 2, 1, m, 0);
        check(m[0] == 200 && m[1] == 0 && m[2] == 8, "stereo to mono (average)");
        short[] same = new short[6];
        FmAudioConvert.channels(two, 0, 3, 2, 2, same, 0);
        check(java.util.Arrays.equals(two, same), "same channels: copy");
        short[] six = new short[12];
        six[2] = 10000;
        short[] out2 = new short[4];
        FmAudioConvert.channels(six, 0, 2, 6, 2, out2, 0);
        check(out2[0] == out2[1] && out2[0] > 4000, "5.1 to stereo");
        short[] out1 = new short[2];
        FmAudioConvert.channels(six, 0, 2, 6, 1, out1, 0);
        check(out1[0] > 4000, "5.1 to mono");
        short[] off = new short[8];
        FmAudioConvert.channels(two, 2, 2, 2, 1, off, 3);
        check(off[3] == 0 && off[4] == 8, "offsets");
    }

    static short[] resampleAll(short[] in, int ch, int from, int to, int chunk) {
        FmResampler r = new FmResampler(ch, from, to);
        short[] out = new short[(int) ((long) in.length / ch * to / from + 100) * ch];
        int outFrames = 0;
        int frames = in.length / ch;
        for (int p = 0; p < frames; p += chunk) {
            int n = Math.min(chunk, frames - p);
            short[] tmp = new short[r.maxOutFrames(n) * ch];
            int got = r.process(in, p * ch, n, tmp, 0);
            System.arraycopy(tmp, 0, out, outFrames * ch, got * ch);
            outFrames += got;
        }
        return java.util.Arrays.copyOf(out, outFrames * ch);
    }

    static double zc(short[] d, int ch, int rate, int from, int to) {
        int c = 0;
        for (int i = from + 1; i < to; i++) if ((d[(i - 1) * ch] < 0) != (d[i * ch] < 0)) c++;
        return c / ((to - from) / (double) rate) / 2.0;
    }

    static void resampler() {
        int[][] pairs = {{48000, 44100}, {44100, 48000}, {48000, 16000}, {44100, 22050}, {22050, 44100}, {32000, 48000}, {44100, 12000}};
        for (int[] p : pairs) {
            for (int ch = 1; ch <= 2; ch++) {
                short[] in = sine(p[0], ch, 440, 12000, 2);
                short[] out = resampleAll(in, ch, p[0], p[1], 1000);
                int inF = in.length / ch, outF = out.length / ch;
                double expected = inF * (double) p[1] / p[0];
                String tag = " (" + p[0] + " to " + p[1] + ", " + ch + " ch)";
                check(Math.abs(outF - expected) <= 3, "resample length" + tag + " " + outF + " vs " + expected);
                double hz = zc(out, ch, p[1], outF / 4, outF * 3 / 4);
                check(Math.abs(hz - 440) < 6, "resample pitch" + tag + " " + hz);
                double r = rms(out, outF / 4, outF * 3 / 4, ch) / rms(in, inF / 4, inF * 3 / 4, ch);
                check(r > 0.9 && r < 1.05, "resample level" + tag + " " + r);
            }
        }
        // any chunk size gives the same result
        Random rnd = new Random(3);
        short[] noise = new short[44100 * 2];
        for (int i = 0; i < noise.length; i++) noise[i] = (short) (rnd.nextGaussian() * 3000);
        short[] a = resampleAll(noise, 2, 44100, 16000, noise.length / 2);
        short[] b = resampleAll(noise, 2, 44100, 16000, 777);
        short[] c = resampleAll(noise, 2, 44100, 16000, 1);
        check(java.util.Arrays.equals(a, b) && java.util.Arrays.equals(a, c), "resample: any chunk size gives the same sound");
        // a tone above the new half rate is made much quieter instead of turning into a wrong tone
        short[] high = sine(48000, 1, 11000, 12000, 1);
        short[] down = resampleAll(high, 1, 48000, 16000, 2000);
        double rr = rms(down, 1000, down.length - 1000, 1) / rms(high, 1000, high.length - 1000, 1);
        check(rr < 0.5, "resample: a 11 kHz tone is reduced before going to 16 kHz, level " + rr);
        // identity
        FmResampler id = new FmResampler(2, 44100, 44100);
        short[] s = sine(44100, 2, 1000, 8000, 0.1);
        short[] o = new short[id.maxOutFrames(s.length / 2) * 2];
        int n = id.process(s, 0, s.length / 2, o, 0);
        boolean same = n == s.length / 2 && id.isIdentity();
        for (int i = 0; same && i < n * 2; i++) if (o[i] != s[i]) same = false;
        check(same, "resample: same rate gives the same samples");
    }
}
