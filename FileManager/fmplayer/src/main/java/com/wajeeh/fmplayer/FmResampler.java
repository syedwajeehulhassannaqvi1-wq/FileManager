package com.wajeeh.fmplayer;

/**
 * Changes the sample rate of 16 bit interleaved sound while it streams in. Linear interpolation; when the rate goes
 * down a short average filter first removes the high tones that would otherwise turn into wrong low tones.
 */
public final class FmResampler {

    private final int ch;
    private final double step;       // input frames per output frame
    private final long srcRate, dstRate;
    private final int box;           // length of the average filter (1 = off)
    private final float[] hist;      // last box-1 input frames (per channel) for the filter
    private final float[] prev;      // last filtered frame of the previous call
    private long pos = 0;            // position of the next output frame in units of 1/dstRate, relative to the "prev" frame
    private boolean started = false;
    private float[] filtered = new float[0];

    public FmResampler(int channels, int srcRate, int dstRate) {
        this.ch = channels;
        this.step = srcRate / (double) dstRate;
        this.srcRate = srcRate;
        this.dstRate = dstRate;
        this.box = step > 1.0 ? (int) Math.max(1, Math.round(step)) : 1;
        this.hist = new float[Math.max(0, box - 1) * ch];
        this.prev = new float[ch];
    }

    public boolean isIdentity() {
        return step == 1.0;
    }

    /** Number of frames that process() can write for this many input frames at most. */
    public int maxOutFrames(int inFrames) {
        return (int) (inFrames / step) + 3;
    }

    /** Returns the number of output frames written to out (room for maxOutFrames(frames) * channels samples). */
    public int process(short[] in, int inOff, int frames, short[] out, int outOff) {
        if (frames <= 0) return 0;
        if (filtered.length < frames * ch) filtered = new float[frames * ch];
        // 1. average filter
        if (box > 1) {
            int hl = (box - 1);
            for (int i = 0; i < frames; i++) {
                for (int c = 0; c < ch; c++) {
                    float sum = in[inOff + i * ch + c];
                    for (int k = 1; k < box; k++) {
                        int j = i - k;
                        sum += j >= 0 ? in[inOff + j * ch + c] : hist[(hl + j) * ch + c];
                    }
                    filtered[i * ch + c] = sum / box;
                }
            }
            // keep the last box-1 input frames
            float[] nh = new float[hist.length];
            for (int k = 0; k < hl; k++) {
                int j = frames - hl + k;
                for (int c = 0; c < ch; c++) {
                    nh[k * ch + c] = j >= 0 ? in[inOff + j * ch + c] : hist[(hl + j) * ch + c];
                }
            }
            System.arraycopy(nh, 0, hist, 0, hist.length);
        } else {
            for (int i = 0; i < frames * ch; i++) filtered[i] = in[inOff + i];
        }
        // 2. linear interpolation. Virtual index 0 = last frame of the previous call, 1..frames = this call.
        // The position is counted in whole numbers (units of 1/dstRate), so any chunk size gives the same result.
        if (!started) {
            for (int c = 0; c < ch; c++) prev[c] = filtered[c];
            pos = dstRate;
            started = true;
        }
        int n = 0;
        while (true) {
            long idx = pos / dstRate;
            long rem = pos % dstRate;
            if (idx > frames || (idx == frames && rem != 0)) break;
            double f = rem / (double) dstRate;
            int i = (int) idx;
            for (int c = 0; c < ch; c++) {
                double a = i == 0 ? prev[c] : filtered[(i - 1) * ch + c];
                double v = a;
                if (rem != 0) {
                    double b = filtered[i * ch + c];
                    v = a + (b - a) * f;
                }
                long r = Math.round(v);
                if (r > 32767) r = 32767;
                else if (r < -32768) r = -32768;
                out[outOff + n * ch + c] = (short) r;
            }
            n++;
            pos += srcRate;
        }
        pos -= (long) frames * dstRate;
        for (int c = 0; c < ch; c++) prev[c] = filtered[(frames - 1) * ch + c];
        return n;
    }
}
