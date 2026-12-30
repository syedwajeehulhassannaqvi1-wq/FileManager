package com.wajeeh.fmplayer;

public final class FmTimeStretch {
    private final int ch;
    private final int n;
    private final int hs;
    private final int delta;
    private final float[] win;

    private double speed = 1.0;

    private float[] in;
    private float[] mono;
    private int inCount;
    private long inBase;
    private long totalIn;
    private long realTotal = -1;

    private double ideal;
    private long prevStart = -1;
    private boolean first = true;
    private boolean eos = false;
    private boolean finished = false;

    private double expectedDone;
    private long inSinceSpeed;
    private long producedOut;
    private final float[] tail;
    private float[] out;
    private int outStart, outEnd;

    public FmTimeStretch(int sampleRate, int channels) {
        this.ch = Math.max(1, channels);
        int w = (int) Math.round(sampleRate * 0.032);
        if ((w & 1) == 1) w++;
        this.n = Math.max(64, w);
        this.hs = n / 2;
        this.delta = Math.max(16, (int) Math.round(sampleRate * 0.012));
        this.win = new float[n];
        for (int i = 0; i < n; i++) win[i] = (float) (0.5 - 0.5 * Math.cos(2 * Math.PI * i / n));
        this.tail = new float[hs * ch];
        this.in = new float[(n * 8) * ch];
        this.mono = new float[n * 8];
        this.out = new float[(n * 8) * ch];
    }

    public void setSpeed(double s) {
        if (s < 0.1) s = 0.1;
        if (s > 10) s = 10;
        if (s != speed) {
            expectedDone += inSinceSpeed / speed;
            inSinceSpeed = 0;
            speed = s;
        }
    }

    private double expectedOut() {
        return expectedDone + inSinceSpeed / speed;
    }

    public void reset() {
        inCount = 0;
        inBase = 0;
        totalIn = 0;
        realTotal = -1;
        ideal = 0;
        prevStart = -1;
        first = true;
        eos = false;
        finished = false;
        expectedDone = 0;
        inSinceSpeed = 0;
        producedOut = 0;
        java.util.Arrays.fill(tail, 0f);
        outStart = 0;
        outEnd = 0;
    }

    public int available() {
        return (outEnd - outStart) / ch;
    }

    public void write(short[] data, int offset, int frames) {
        if (eos || frames <= 0) return;
        ensureInput(frames);
        int base = inCount;
        for (int f = 0; f < frames; f++) {
            float sum = 0;
            for (int c = 0; c < ch; c++) {
                float v = data[offset + f * ch + c];
                in[(base + f) * ch + c] = v;
                sum += v;
            }
            mono[base + f] = sum / ch;
        }
        inCount += frames;
        totalIn += frames;
        inSinceSpeed += frames;
        produce();
    }

    public void flush() {
        if (eos) return;
        eos = true;
        realTotal = totalIn;
        produce();
    }

    public int read(short[] dst, int offset, int maxFrames) {
        int frames = Math.min(maxFrames, available());
        int samples = frames * ch;
        for (int i = 0; i < samples; i++) {
            float v = out[outStart + i];
            long r = Math.round(v);
            if (r > 32767) r = 32767;
            else if (r < -32768) r = -32768;
            dst[offset + i] = (short) r;
        }
        outStart += samples;
        if (outStart == outEnd) {
            outStart = 0;
            outEnd = 0;
        }
        return frames;
    }

    private void produce() {
        while (!finished) {
            long c;
            long need;
            long lo = 0, hi = 0, t = 0;
            long center = Math.round(ideal);
            if (first) {
                c = Math.max(inBase, center);
                need = c + n;
            } else {
                t = prevStart + hs;
                lo = Math.max(Math.max(0, inBase), center - delta);
                hi = Math.max(lo, center + delta);
                c = 0;
                need = Math.max(hi + n, t + hs);
            }
            if (eos && center >= realTotal) {
                appendTail();
                finished = true;
                return;
            }
            if (need > totalIn) {
                if (!eos) return;
                pad(need - totalIn);
            }
            if (!first) c = bestStart(t, lo, hi, Math.min(Math.max(center, lo), hi));
            addPiece(c);
            first = false;
            prevStart = c;
            ideal += hs * speed;
            trim();
        }
    }

    private long bestStart(long t, long lo, long hi, long center) {
        int tOff = (int) (t - inBase);
        long best = center;
        float bestCost = Float.MAX_VALUE;
        long maxD = Math.max(center - lo, hi - center);
        for (long d = 0; d <= maxD; d++) {
            for (int s = 0; s < 2; s++) {
                if (d == 0 && s == 1) continue;
                long cand = s == 0 ? center + d : center - d;
                if (cand < lo || cand > hi) continue;
                int cOff = (int) (cand - inBase);
                float cost = 0;
                for (int i = 0; i < hs; i += 2) {
                    float diff = mono[tOff + i] - mono[cOff + i];
                    cost += diff < 0 ? -diff : diff;
                    if (cost >= bestCost) break;
                }
                if (cost < bestCost) {
                    bestCost = cost;
                    best = cand;
                }
            }
        }
        return best;
    }

    private void addPiece(long c) {
        int off = (int) (c - inBase);
        for (int i = 0; i < hs; i++) {
            float w = win[i];
            for (int k = 0; k < ch; k++) tail[i * ch + k] += in[(off + i) * ch + k] * w;
        }
        emitTail();
        for (int i = 0; i < hs; i++) {
            float w = win[hs + i];
            for (int k = 0; k < ch; k++) tail[i * ch + k] = in[(off + hs + i) * ch + k] * w;
        }
    }

    private void appendTail() {
        if (first) return;
        emitTail();
        java.util.Arrays.fill(tail, 0f);
    }

    private void emitTail() {
        int count = hs;
        if (eos) {
            long allowed = (long) Math.ceil(expectedOut()) - producedOut;
            count = (int) Math.max(0, Math.min(hs, allowed));
        }
        ensureOut(count * ch);
        System.arraycopy(tail, 0, out, outEnd, count * ch);
        outEnd += count * ch;
        producedOut += count;
    }

    private void pad(long frames) {
        ensureInput((int) frames);
        int base = inCount;
        for (int f = 0; f < frames; f++) {
            for (int k = 0; k < ch; k++) in[(base + f) * ch + k] = 0f;
            mono[base + f] = 0f;
        }
        inCount += (int) frames;
        totalIn += frames;
    }

    private void trim() {
        long next = Math.round(ideal);
        long keepFrom = Math.min(prevStart + hs, Math.max(0, next - delta));
        long drop = keepFrom - inBase;
        if (drop < 4096 || drop > inCount) return;
        int d = (int) drop;
        System.arraycopy(in, d * ch, in, 0, (inCount - d) * ch);
        System.arraycopy(mono, d, mono, 0, inCount - d);
        inCount -= d;
        inBase += d;
    }

    private void ensureInput(int more) {
        int need = inCount + more;
        if (need > mono.length) {
            int cap = Math.max(need, mono.length * 2);
            in = java.util.Arrays.copyOf(in, cap * ch);
            mono = java.util.Arrays.copyOf(mono, cap);
        }
    }

    private void ensureOut(int more) {
        if (outStart > 0 && outEnd + more > out.length) {
            System.arraycopy(out, outStart, out, 0, outEnd - outStart);
            outEnd -= outStart;
            outStart = 0;
        }
        if (outEnd + more > out.length) out = java.util.Arrays.copyOf(out, Math.max(outEnd + more, out.length * 2));
    }
}
