package com.wajeeh.fmplayer;

/**
 * Five band equalizer with presets. It works on 16 bit PCM (interleaved) and does not need anything from the phone.
 * Every band is a "peaking" filter (a bell curve at one frequency).
 */
public final class FmEqualizer {

    public static final int BANDS = 5;
    private static final double[] FREQ = {60, 230, 910, 3600, 14000};
    private static final double Q = 0.9;

    private static final String[] NAMES = {
            "Flat", "Bass boost", "Bass reduce", "Treble boost", "Treble reduce",
            "Speech", "Rock", "Pop", "Jazz", "Classical", "Dance", "Loudness"};
    // gain in dB for the five bands of every preset
    private static final double[][] GAINS = {
            {0, 0, 0, 0, 0},
            {6, 4, 0, 0, 0},
            {-5, -3, 0, 0, 0},
            {0, 0, 0, 4, 6},
            {0, 0, 0, -3, -5},
            {-4, -1, 3, 4, 1},
            {5, 3, -2, 3, 5},
            {-1, 3, 5, 2, -2},
            {4, 2, -2, 2, 5},
            {4, 3, -2, -2, 3},
            {6, 4, 0, 3, 3},
            {6, 2, -1, 2, 5}};

    public static int presetCount() {
        return NAMES.length;
    }

    public static String presetName(int i) {
        return i >= 0 && i < NAMES.length ? NAMES[i] : null;
    }

    public static double presetGainDb(int preset, int band) {
        return GAINS[preset][band];
    }

    private int preset = -1;      // -1 = off
    private int sampleRate = 44100;
    private int channels = 2;
    private final double[] b0 = new double[BANDS], b1 = new double[BANDS], b2 = new double[BANDS];
    private final double[] a1 = new double[BANDS], a2 = new double[BANDS];
    private final boolean[] bandOn = new boolean[BANDS];
    private double[][] z1 = new double[8][BANDS];
    private double[][] z2 = new double[8][BANDS];
    private double preamp = 1.0;
    private boolean active = false;

    public synchronized void configure(int sampleRate, int channels) {
        this.sampleRate = Math.max(8000, sampleRate);
        this.channels = Math.max(1, Math.min(8, channels));
        recompute();
    }

    /** -1 turns the equalizer off. */
    public synchronized void setPreset(int p) {
        preset = (p < 0 || p >= NAMES.length) ? -1 : p;
        recompute();
    }

    public synchronized int getPreset() {
        return preset;
    }

    private void recompute() {
        active = preset > 0;   // preset 0 is "Flat": nothing to do
        z1 = new double[8][BANDS];
        z2 = new double[8][BANDS];
        if (!active) return;
        double maxGain = 0;
        for (int i = 0; i < BANDS; i++) maxGain = Math.max(maxGain, GAINS[preset][i]);
        preamp = Math.pow(10, (-maxGain * 0.75) / 20.0);   // a little room so the louder bands do not clip
        for (int i = 0; i < BANDS; i++) {
            double db = GAINS[preset][i];
            bandOn[i] = db != 0 && FREQ[i] < sampleRate * 0.45;
            if (!bandOn[i]) continue;
            double A = Math.pow(10, db / 40.0);
            double w0 = 2 * Math.PI * FREQ[i] / sampleRate;
            double alpha = Math.sin(w0) / (2 * Q);
            double cos = Math.cos(w0);
            double a0 = 1 + alpha / A;
            b0[i] = (1 + alpha * A) / a0;
            b1[i] = (-2 * cos) / a0;
            b2[i] = (1 - alpha * A) / a0;
            a1[i] = (-2 * cos) / a0;
            a2[i] = (1 - alpha / A) / a0;
        }
    }

    /** Changes the samples in place. count = number of shorts (frames * channels). */
    public synchronized void process(short[] buf, int offset, int count) {
        if (!active) return;
        int ch = channels;
        for (int i = 0; i + ch <= count; i += ch) {
            for (int c = 0; c < ch; c++) {
                double x = buf[offset + i + c] * preamp;
                double[] s1 = z1[c];
                double[] s2 = z2[c];
                for (int k = 0; k < BANDS; k++) {
                    if (!bandOn[k]) continue;
                    double y = b0[k] * x + s1[k];
                    s1[k] = b1[k] * x - a1[k] * y + s2[k];
                    s2[k] = b2[k] * x - a2[k] * y;
                    x = y;
                }
                long r = Math.round(x);
                if (r > 32767) r = 32767;
                else if (r < -32768) r = -32768;
                buf[offset + i + c] = (short) r;
            }
        }
    }
}
