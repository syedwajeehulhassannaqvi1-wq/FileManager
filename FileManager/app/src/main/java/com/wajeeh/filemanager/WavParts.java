package com.wajeeh.filemanager;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;

final class WavParts {
    private WavParts() {
    }

    static long[] info(File wav) throws IOException {
        RandomAccessFile r = new RandomAccessFile(wav, "r");
        try {
            r.seek(22);
            int channels = r.read() | r.read() << 8;
            int rate = r.read() | r.read() << 8 | r.read() << 16 | r.read() << 24;
            return new long[]{rate, channels, (r.length() - 44) / (channels * 2)};
        } finally {
            r.close();
        }
    }

    static final int FINE_RATE = 48000;

    static boolean fits(long partUs, long rate) {
        return partUs / 1000 * rate % 1000 == 0;
    }

    static boolean toFineRate(File wav, File out, java.util.concurrent.atomic.AtomicBoolean stop)
            throws IOException {
        long[] i = info(wav);
        int rate = (int) i[0], ch = (int) i[1];
        long frames = i[2], made = frames * FINE_RATE / rate;
        int g = FINE_RATE, b = rate;
        while (b != 0) {
            int r = g % b;
            g = b;
            b = r;
        }
        double cut = Math.min(1.0, (double) FINE_RATE / rate);
        int half = (int) Math.ceil(16 / cut), taps = half * 2;
        double[][] table = new double[FINE_RATE / g][taps];
        for (int p = 0; p < table.length; p++) {
            double sum = 0;
            for (int k = 0; k < taps; k++) {
                double x = k - (half - 1) - (double) p * g / FINE_RATE, y = Math.PI * cut * x;
                double v = (x == 0 ? 1 : Math.sin(y) / y) * (0.5 + 0.5 * Math.cos(Math.PI * x / half));
                sum += table[p][k] = v;
            }
            for (int k = 0; k < taps; k++) table[p][k] /= sum;
        }
        RandomAccessFile in = new RandomAccessFile(wav, "r");
        java.io.OutputStream os = null;
        try {
            os = new java.io.BufferedOutputStream(new java.io.FileOutputStream(out), 65536);
            os.write(com.wajeeh.fmedit.PcmCutter.wavHeader(FINE_RATE, ch, made * ch * 2));
            byte[] buf = new byte[16384 * ch * 2];
            long base = 0, have = 0;
            for (long n = 0; n < made; n++) {
                long pos = n * rate, at = pos / FINE_RATE, first = at - (half - 1);
                long low = Math.max(0, first), high = Math.min(frames - 1, first + taps - 1);
                if (low < base || high >= base + have) {
                    if (stop.get()) return false;
                    base = low;
                    have = Math.min(16384, frames - base);
                    in.seek(44 + base * ch * 2);
                    in.readFully(buf, 0, (int) have * ch * 2);
                }
                double[] w = table[(int) (pos % FINE_RATE / g)];
                for (int c = 0; c < ch; c++) {
                    double sum = 0;
                    for (int k = 0; k < taps; k++) {
                        long s = Math.max(0, Math.min(frames - 1, first + k));
                        int o = (int) (s - base) * ch * 2 + c * 2;
                        sum += w[k] * (short) ((buf[o] & 255) | buf[o + 1] << 8);
                    }
                    int v = (int) Math.max(-32768, Math.min(32767, Math.round(sum)));
                    os.write(v);
                    os.write(v >> 8);
                }
            }
            return true;
        } finally {
            in.close();
            if (os != null) os.close();
        }
    }

    static void exactLength(File wav, long ms, java.util.concurrent.atomic.AtomicBoolean stop)
            throws IOException {
        fit(wav, ms, false, 1, stop);
    }

    static boolean fit(File wav, long ms, boolean openEnd, int parts, java.util.concurrent.atomic.AtomicBoolean stop)
            throws IOException {
        long[] i = info(wav);
        long sourceRate = i[0];
        if (ms <= 0) throw new IOException("The selected time is empty");
        if (!fits(ms * 1000, i[0])) {
            File fine = new File(wav.getPath() + ".fine");
            try {
                if (!toFineRate(wav, fine, stop)) return false;
                if (!fine.renameTo(wav)) throw new IOException("The exact file could not be saved");
            } finally {
                fine.delete();
            }
            i = info(wav);
        }
        long want = ms * i[0] / 1000, have = i[2];
        long slack = ((parts + 1) * i[0] + sourceRate - 1) / sourceRate + 1;
        boolean wrong = have < want - slack || have > want + slack;
        if (wrong && !openEnd) {
            throw new IOException("Wrong length: wanted " + want + " samples, got " + have + " at " + i[0] + " Hz");
        }
        if (wrong && (have < want || have - want > i[0] / 10)) return false;
        if (have == 0) throw new IOException("Nothing could be saved");
        int frame = (int) i[1] * 2;
        RandomAccessFile r = new RandomAccessFile(wav, "rw");
        try {
            if (have < want) {
                byte[] last = new byte[frame];
                r.seek(44 + (have - 1) * frame);
                r.readFully(last);
                for (long n = have; n < want; n++) r.write(last);
            }
            r.setLength(44 + want * frame);
            r.seek(0);
            r.write(com.wajeeh.fmedit.PcmCutter.wavHeader((int) i[0], (int) i[1], want * frame));
        } finally {
            r.close();
        }
        return true;
    }

    static void write(File wav, File out, long fromFrame, long frames, int rate, int channels) throws IOException {
        RandomAccessFile in = new RandomAccessFile(wav, "r");
        RandomAccessFile to = null;
        try {
            to = new RandomAccessFile(out, "rw");
            to.setLength(0);
            long left = frames * channels * 2;
            to.write(com.wajeeh.fmedit.PcmCutter.wavHeader(rate, channels, left));
            in.seek(44 + fromFrame * channels * 2);
            byte[] buf = new byte[65536];
            while (left > 0) {
                int n = (int) Math.min(buf.length, left);
                in.readFully(buf, 0, n);
                to.write(buf, 0, n);
                left -= n;
            }
        } finally {
            in.close();
            if (to != null) to.close();
        }
    }
}
