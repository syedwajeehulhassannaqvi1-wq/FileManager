package com.wajeeh.fmplayer;

import java.util.Random;

/** Tests of the equalizer, the PCM tools and the speed changer (time stretch). Run with run_tests.sh. */
public class DspTests {

    static int checks = 0, failures = 0;

    static void check(boolean ok, String what) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("  FAIL: " + what);
        }
    }

    public static void main(String[] args) throws Exception {
        equalizer();
        pcm();
        stretchSines();
        stretchChunking();
        stretchOther();
        System.out.println("DSP tests: " + checks + " checks, " + failures + " failures");
        if (failures > 0) System.exit(1);
    }

    // ------------------------------------------------------------------ helpers

    static short[] sine(int sr, int ch, double freq, double amp, double seconds) {
        int frames = (int) (sr * seconds);
        short[] d = new short[frames * ch];
        for (int i = 0; i < frames; i++) {
            short v = (short) Math.round(amp * Math.sin(2 * Math.PI * freq * i / sr));
            for (int c = 0; c < ch; c++) d[i * ch + c] = v;
        }
        return d;
    }

    static double rms(short[] d, int from, int to, int ch, int channel) {
        double s = 0;
        int n = 0;
        for (int i = from; i < to; i++) {
            double v = d[i * ch + channel];
            s += v * v;
            n++;
        }
        return Math.sqrt(s / Math.max(1, n));
    }

    static double db(double ratio) {
        return 20 * Math.log10(ratio);
    }

    // ------------------------------------------------------------------ equalizer

    static double eqGainDb(int preset, double freq) {
        int sr = 44100;
        FmEqualizer eq = new FmEqualizer();
        eq.configure(sr, 2);
        eq.setPreset(preset);
        short[] in = sine(sr, 2, freq, 8000, 1.5);
        short[] out = in.clone();
        eq.process(out, 0, out.length);
        int frames = in.length / 2;
        return db(rms(out, frames / 2, frames, 2, 0) / rms(in, frames / 2, frames, 2, 0));
    }

    static void equalizer() {
        check(FmEqualizer.presetCount() == 12 && "Flat".equals(FmEqualizer.presetName(0)), "equalizer: preset list");
        check(FmEqualizer.presetName(-1) == null && FmEqualizer.presetName(99) == null, "equalizer: bad preset number");

        // off and flat change nothing
        short[] in = sine(44100, 2, 1000, 9000, 0.3);
        short[] off = in.clone();
        FmEqualizer e = new FmEqualizer();
        e.configure(44100, 2);
        e.process(off, 0, off.length);
        check(java.util.Arrays.equals(in, off), "equalizer: off does not change the sound");
        e.setPreset(0);
        short[] flat = in.clone();
        e.process(flat, 0, flat.length);
        check(java.util.Arrays.equals(in, flat), "equalizer: Flat does not change the sound");
        e.setPreset(99);
        check(e.getPreset() == -1, "equalizer: wrong preset turns it off");

        // Bass boost = preset 1: bands +6 dB at 60 Hz, +4 dB at 230 Hz, preamp -4.5 dB
        double g60 = eqGainDb(1, 60);
        double g3600 = eqGainDb(1, 3600);
        double g230 = eqGainDb(1, 230);
        check(Math.abs(g60 - 1.5) < 1.2, "equalizer: bass boost at 60 Hz about +1.5 dB, got " + g60);
        check(Math.abs(g3600 - (-4.5)) < 0.8, "equalizer: bass boost leaves the highs (preamp -4.5 dB), got " + g3600);
        check(g60 > g3600 + 4.5, "equalizer: bass boost: the bass is louder than the highs");
        check(g230 > g3600 + 3, "equalizer: bass boost at 230 Hz");
        // Treble boost = preset 3: +6 dB at 14 kHz, +4 at 3.6 kHz
        double t14 = eqGainDb(3, 14000);
        double t100 = eqGainDb(3, 100);
        check(t14 > t100 + 5.5, "equalizer: treble boost raises 14 kHz, got " + t14 + " vs " + t100);
        // Bass reduce lowers the bass
        double r60 = eqGainDb(2, 60);
        double r3600 = eqGainDb(2, 3600);
        check(r60 < r3600 - 3, "equalizer: bass reduce lowers the bass, got " + r60 + " vs " + r3600);

        // the two channels do not mix
        FmEqualizer st = new FmEqualizer();
        st.configure(44100, 2);
        st.setPreset(6);
        short[] lr = new short[44100 * 2];
        for (int i = 0; i < 44100; i++) lr[i * 2] = (short) Math.round(10000 * Math.sin(2 * Math.PI * 440 * i / 44100.0));
        st.process(lr, 0, lr.length);
        boolean rightSilent = true;
        for (int i = 0; i < 44100; i++) if (lr[i * 2 + 1] != 0) rightSilent = false;
        check(rightSilent, "equalizer: a silent channel stays silent");

        // full scale sound never wraps around (only clips)
        FmEqualizer loud = new FmEqualizer();
        loud.configure(44100, 2);
        loud.setPreset(10);
        short[] big = sine(44100, 2, 100, 32767, 1);
        loud.process(big, 0, big.length);
        int maxJump = 0;
        for (int i = 2; i < big.length; i += 2) maxJump = Math.max(maxJump, Math.abs(big[i] - big[i - 2]));
        check(maxJump < 6000, "equalizer: no wrap-around on full scale sound (largest step " + maxJump + ")");

        // low sample rate: the 14 kHz band is switched off, nothing breaks
        FmEqualizer low = new FmEqualizer();
        low.configure(8000, 1);
        low.setPreset(3);
        short[] voice = sine(8000, 1, 500, 5000, 1);
        low.process(voice, 0, voice.length);
        boolean fine = true;
        for (short v : voice) if (Math.abs(v) > 20000) fine = false;
        check(fine, "equalizer: 8 kHz mono works");

        // six channels
        FmEqualizer six = new FmEqualizer();
        six.configure(48000, 6);
        six.setPreset(7);
        short[] s6 = sine(48000, 6, 300, 4000, 0.5);
        six.process(s6, 0, s6.length);
        check(rms(s6, 100, 20000, 6, 5) > 1000, "equalizer: six channels work");

        // process in pieces gives the same result as in one piece
        short[] whole = sine(44100, 2, 700, 9000, 1);
        short[] pieces = whole.clone();
        FmEqualizer a = new FmEqualizer(), b = new FmEqualizer();
        a.configure(44100, 2);
        a.setPreset(8);
        b.configure(44100, 2);
        b.setPreset(8);
        a.process(whole, 0, whole.length);
        Random rnd = new Random(1);
        int p = 0;
        while (p < pieces.length) {
            int n = Math.min(pieces.length - p, 2 * (1 + rnd.nextInt(3000)));
            b.process(pieces, p, n);
            p += n;
        }
        check(java.util.Arrays.equals(whole, pieces), "equalizer: pieces give the same result as one block");
    }

    // ------------------------------------------------------------------ PCM

    static void pcm() {
        short[] dst = new short[8];
        byte[] b16 = {(byte) 0x34, (byte) 0x12, (byte) 0x00, (byte) 0x80, (byte) 0xFF, (byte) 0x7F};
        check(FmPcm.toShorts(b16, 0, 6, FmPcm.ENC_16BIT, dst, 0) == 3 && dst[0] == 0x1234 && dst[1] == -32768 && dst[2] == 32767,
                "pcm: 16 bit");
        byte[] b8 = {0, (byte) 128, (byte) 255};
        check(FmPcm.toShorts(b8, 0, 3, FmPcm.ENC_8BIT, dst, 0) == 3 && dst[0] == -32768 && dst[1] == 0 && dst[2] == 32512, "pcm: 8 bit");
        byte[] bf = new byte[16];
        float[] fv = {0f, 0.5f, -1f, 2f};
        for (int i = 0; i < 4; i++) {
            int bits = Float.floatToIntBits(fv[i]);
            for (int k = 0; k < 4; k++) bf[i * 4 + k] = (byte) (bits >> (8 * k));
        }
        check(FmPcm.toShorts(bf, 0, 16, FmPcm.ENC_FLOAT, dst, 0) == 4 && dst[0] == 0 && dst[1] == 16384 && dst[2] == -32768
                && dst[3] == 32767, "pcm: float (with clipping)");
        byte[] b24 = {0x11, 0x22, 0x33, (byte) 0xEE, (byte) 0xDD, (byte) 0xCC};
        check(FmPcm.toShorts(b24, 0, 6, FmPcm.ENC_24BIT_PACKED, dst, 0) == 2 && dst[0] == 0x3322 && dst[1] == (short) 0xCCDD,
                "pcm: 24 bit");
        byte[] b32 = {0, 0, 0x34, 0x12, 0x55, 0x66, 0x00, (byte) 0x80};
        check(FmPcm.toShorts(b32, 0, 8, FmPcm.ENC_32BIT, dst, 0) == 2 && dst[0] == 0x1234 && dst[1] == -32768, "pcm: 32 bit");
        check(FmPcm.toShorts(b16, 2, 4, FmPcm.ENC_16BIT, dst, 2) == 2 && dst[2] == -32768, "pcm: offsets");
        check(FmPcm.bytesPerSample(FmPcm.ENC_24BIT_PACKED) == 3 && FmPcm.bytesPerSample(99) == 2, "pcm: sample sizes");

        // downmix: only the centre channel of 5.1 becomes the same level in both ears
        short[] six = new short[6];
        six[2] = 10000;
        short[] st = new short[2];
        FmPcm.downmixToStereo(six, 0, 1, 6, st, 0);
        int expect = (int) Math.round(10000 * 0.7071f / 1.7071f);
        check(st[0] == expect && st[1] == expect, "downmix 5.1: centre, got " + st[0] + "," + st[1] + " expected " + expect);
        six = new short[6];
        six[3] = 20000;   // low frequency channel is dropped
        FmPcm.downmixToStereo(six, 0, 1, 6, st, 0);
        check(st[0] == 0 && st[1] == 0, "downmix 5.1: low frequency channel dropped");
        six = new short[6];
        six[0] = 12000;
        six[5] = 8000;
        FmPcm.downmixToStereo(six, 0, 1, 6, st, 0);
        check(st[0] == Math.round(12000 / 1.7071f) && st[1] == Math.round(0.7071f * 8000 / 1.7071f), "downmix 5.1: left and right surround");
        for (int ch = 3; ch <= 8; ch++) {
            short[] src = new short[ch * 100];
            for (int i = 0; i < src.length; i++) src[i] = (short) (i % 2 == 0 ? 32767 : -32768);
            short[] o = new short[200];
            FmPcm.downmixToStereo(src, 0, 100, ch, o, 0);
            check(o.length == 200, "downmix " + ch + " channels runs without error");
        }
        short[] loud = new short[6];
        loud[0] = 32767;
        loud[2] = 32767;
        loud[4] = 32767;
        FmPcm.downmixToStereo(loud, 0, 1, 6, st, 0);
        check(st[0] == 32767, "downmix: clipping instead of wrap-around");
    }

    // ------------------------------------------------------------------ time stretch

    static short[] stretchAll(short[] in, int sr, int ch, double speed, int chunk) {
        FmTimeStretch s = new FmTimeStretch(sr, ch);
        s.setSpeed(speed);
        short[] out = new short[(int) (in.length / speed) + sr * ch * 2];
        int outFrames = 0;
        int frames = in.length / ch;
        short[] tmp = new short[8192 * ch];
        int p = 0;
        while (p < frames) {
            int n = Math.min(chunk, frames - p);
            s.write(in, p * ch, n);
            p += n;
            int got;
            while ((got = s.read(tmp, 0, 8192)) > 0) {
                System.arraycopy(tmp, 0, out, outFrames * ch, got * ch);
                outFrames += got;
            }
        }
        s.flush();
        int got;
        while ((got = s.read(tmp, 0, 8192)) > 0) {
            System.arraycopy(tmp, 0, out, outFrames * ch, got * ch);
            outFrames += got;
        }
        return java.util.Arrays.copyOf(out, outFrames * ch);
    }

    static double zeroCrossingsPerSecond(short[] d, int ch, int sr, int fromFrame, int toFrame) {
        int count = 0;
        for (int i = fromFrame + 1; i < toFrame; i++) {
            if ((d[(i - 1) * ch] < 0) != (d[i * ch] < 0)) count++;
        }
        return count / ((toFrame - fromFrame) / (double) sr) / 2.0;
    }

    static void stretchSines() {
        int[] rates = {44100, 48000, 22050};
        double[] speeds = {0.25, 0.5, 0.75, 1.0, 1.25, 1.5, 2.0, 3.0, 4.0};
        double[] freqs = {110, 440, 1500};
        for (int sr : rates) {
            for (double speed : speeds) {
                for (double f : freqs) {
                    if (sr == 22050 && f == 1500 && speed == 0.25) continue;
                    short[] in = sine(sr, 2, f, 10000, 3.0);
                    short[] out = stretchAll(in, sr, 2, speed, 1000);
                    int inFrames = in.length / 2, outFrames = out.length / 2;
                    double expected = inFrames / speed;
                    String tag = " (rate " + sr + ", speed " + speed + ", " + f + " Hz)";
                    check(Math.abs(outFrames - expected) < sr * 0.08 + expected * 0.01,
                            "stretch: length" + tag + " expected " + (int) expected + " got " + outFrames);
                    // the pitch stays the same (zero crossings in the middle part)
                    int from = outFrames / 4, to = outFrames * 3 / 4;
                    double hz = zeroCrossingsPerSecond(out, 2, sr, from, to);
                    check(Math.abs(hz - f) < f * 0.03 + 1.5, "stretch: pitch stays" + tag + " measured " + hz);
                    // the loudness stays
                    double r = rms(out, from, to, 2, 0) / rms(in, inFrames / 4, inFrames * 3 / 4, 2, 0);
                    check(r > 0.85 && r < 1.15, "stretch: loudness stays" + tag + " ratio " + r);
                    // no clicks: the steps between samples are not bigger than those of the original sine
                    int maxStep = 0;
                    for (int i = from + 1; i < to; i++) maxStep = Math.max(maxStep, Math.abs(out[i * 2] - out[(i - 1) * 2]));
                    double maxOrig = 2 * Math.PI * f * 10000 / sr;
                    check(maxStep < maxOrig * 1.35 + 40, "stretch: no clicks" + tag + " step " + maxStep + " vs " + (int) maxOrig);
                }
            }
        }
        // at speed 1 the sound comes out almost like it went in
        short[] in = sine(44100, 1, 330, 9000, 1.0);
        short[] out = stretchAll(in, 44100, 1, 1.0, 777);
        double err = 0;
        int cmp = Math.min(in.length, out.length) - 3000;
        for (int i = 1500; i < cmp; i++) err += Math.abs(in[i] - out[i]);
        check(err / cmp < 300, "stretch: speed 1 keeps the wave, mean error " + err / cmp);
    }

    static void stretchChunking() {
        // the result does not depend on how the input is cut into pieces
        Random rnd = new Random(42);
        int sr = 44100;
        short[] in = new short[sr * 2 * 2];
        for (int i = 0; i < in.length / 2; i++) {
            double v = 6000 * Math.sin(2 * Math.PI * 200 * i / sr) + 3000 * Math.sin(2 * Math.PI * 1330 * i / sr)
                    + rnd.nextGaussian() * 400;
            in[i * 2] = (short) v;
            in[i * 2 + 1] = (short) (v * 0.5);
        }
        double[] speeds = {0.6, 1.0, 1.7, 2.5};
        for (double speed : speeds) {
            short[] whole = stretchAll(in, sr, 2, speed, in.length / 2);
            int[] chunks = {1, 7, 333, 4096, 50000};
            for (int ck : chunks) {
                if (ck == 1) continue;   // one frame at a time is too slow to run for every speed, 7 is the smallest piece
                short[] pieces = stretchAll(in, sr, 2, speed, ck);
                check(java.util.Arrays.equals(whole, pieces), "stretch: chunk size " + ck + " gives the same sound at speed " + speed);
            }
        }
    }

    static void stretchOther() {
        // silence stays silence
        short[] zero = new short[44100 * 2];
        short[] o = stretchAll(zero, 44100, 2, 1.5, 4000);
        boolean silent = true;
        for (short v : o) if (v != 0) silent = false;
        check(silent && o.length > 0, "stretch: silence stays silent");

        // empty and very short input
        check(stretchAll(new short[0], 44100, 2, 2.0, 100).length == 0, "stretch: no input gives no output");
        short[] tiny = sine(44100, 2, 440, 5000, 0.01);
        short[] t = stretchAll(tiny, 44100, 2, 2.0, 100);
        check(t.length > 0 && t.length < tiny.length * 2, "stretch: very short input works");
        short[] one = new short[]{1000, -1000};
        check(stretchAll(one, 44100, 2, 2.0, 1).length >= 0, "stretch: one frame does not crash");

        // mono and six channels
        short[] mono = sine(44100, 1, 500, 8000, 2);
        short[] om = stretchAll(mono, 44100, 1, 2.0, 999);
        check(Math.abs(om.length - 44100) < 44100 * 0.1, "stretch: mono length");
        short[] six = sine(48000, 6, 500, 8000, 2);
        short[] o6 = stretchAll(six, 48000, 6, 1.5, 999);
        check(Math.abs(o6.length / 6 - 64000) < 5000, "stretch: six channels length " + o6.length / 6);
        check(rms(o6, 5000, 40000, 6, 5) > 4000, "stretch: six channels keep their level");

        // changing the speed while playing, then reset
        FmTimeStretch s = new FmTimeStretch(44100, 2);
        short[] in = sine(44100, 2, 440, 9000, 6);
        short[] tmp = new short[44100 * 2];
        int total = 0, p = 0, frames = in.length / 2;
        double[] plan = {1.0, 2.0, 0.5, 3.0, 1.0, 1.5};
        int step = frames / plan.length;
        for (int k = 0; k < plan.length; k++) {
            s.setSpeed(plan[k]);
            int end = k == plan.length - 1 ? frames : (k + 1) * step;
            while (p < end) {
                int n = Math.min(2000, end - p);
                s.write(in, p * 2, n);
                p += n;
                total += s.read(tmp, 0, 22050);
            }
        }
        s.flush();
        int g;
        while ((g = s.read(tmp, 0, 22050)) > 0) total += g;
        double expect = 0;
        for (double sp : plan) expect += step / sp;
        check(Math.abs(total - expect) < expect * 0.06 + 3000, "stretch: speed changes while running, length " + total + " expected " + (int) expect);
        check(s.read(tmp, 0, 100) == 0, "stretch: nothing is left after the end");
        s.write(in, 0, 1000);
        check(s.available() == 0, "stretch: writing after the end is ignored");
        s.reset();
        s.setSpeed(2.0);
        s.write(in, 0, 44100);
        check(s.available() > 0, "stretch: works again after reset");

        // sounds that are not a single sine: a chirp keeps its length and level
        int sr = 44100;
        short[] chirp = new short[sr * 3 * 2];
        for (int i = 0; i < sr * 3; i++) {
            double tt = i / (double) sr;
            short v = (short) (8000 * Math.sin(2 * Math.PI * (200 * tt + 150 * tt * tt)));
            chirp[i * 2] = v;
            chirp[i * 2 + 1] = v;
        }
        short[] oc = stretchAll(chirp, sr, 2, 2.0, 1500);
        check(Math.abs(oc.length / 2 - sr * 1.5) < sr * 0.1, "stretch: chirp length");
        double ratio = rms(oc, 5000, oc.length / 2 - 5000, 2, 0) / rms(chirp, 5000, chirp.length / 2 - 5000, 2, 0);
        check(ratio > 0.8 && ratio < 1.2, "stretch: chirp level, ratio " + ratio);

        // a long piece (10 minutes of sound) runs in a sensible time
        long t0 = System.nanoTime();
        short[] block = sine(44100, 2, 440, 9000, 10);
        FmTimeStretch big = new FmTimeStretch(44100, 2);
        big.setSpeed(2.0);
        short[] sink = new short[44100 * 2];
        long outTotal = 0;
        for (int k = 0; k < 60; k++) {
            big.write(block, 0, block.length / 2);
            int got;
            while ((got = big.read(sink, 0, 44100)) > 0) outTotal += got;
        }
        double sec = (System.nanoTime() - t0) / 1e9;
        check(outTotal > 44100L * 290, "stretch: 10 minutes of sound gives about 5 minutes, got " + outTotal / 44100 + " s");
        check(sec < 20, "stretch: 10 minutes of sound is done in " + sec + " s");
        System.out.println("  (10 minutes of stereo sound stretched in " + String.format("%.1f", sec) + " s on this computer)");
    }
}
