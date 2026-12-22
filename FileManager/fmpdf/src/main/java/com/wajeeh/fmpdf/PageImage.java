package com.wajeeh.fmpdf;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Prepares a scanned page before reading: local black/white limit (for yellow or unevenly lit paper),
 * straightening, removal of ruled lines and dust, and splitting newspaper columns (right column first).
 */
public final class PageImage {

    public static final class Block {
        public final boolean[] ink;
        public final int w, h;
        Block(boolean[] ink, int w, int h) { this.ink = ink; this.w = w; this.h = h; }
    }

    public static List<Block> blocks(int[] argb, int w, int h) {
        boolean[] ink = binarize(argb, w, h);
        clean(ink, w, h);
        double angle = skew(ink, w, h);
        if (Math.abs(angle) >= 0.2) ink = rotate(ink, w, h, angle);
        List<Block> out = new ArrayList<Block>();
        split(ink, w, new int[]{0, 0, w, h}, letterHeight(ink, w, h), out, 0);
        return out;
    }

    /** Sauvola's method: each dot is compared with the mean and spread of its neighbourhood. */
    static boolean[] binarize(int[] argb, int w, int h) {
        int[] gray = new int[w * h];
        for (int i = 0; i < w * h; i++) {
            int p = argb[i];
            gray[i] = (((p >> 16) & 255) * 3 + ((p >> 8) & 255) * 6 + (p & 255)) / 10;
        }
        int r = Math.max(15, w / 60);
        boolean[] ink = new boolean[w * h];
        // running column sums, so memory stays small on large pages
        long[] sum = new long[w], sq = new long[w];
        for (int y = -r; y < h; y++) {
            int add = y + r, drop = y - r - 1;
            for (int x = 0; x < w; x++) {
                if (add < h) { int v = gray[add * w + x]; sum[x] += v; sq[x] += v * v; }
                if (drop >= 0) { int v = gray[drop * w + x]; sum[x] -= v; sq[x] -= v * v; }
            }
            if (y < 0) continue;
            int rows = Math.min(h - 1, y + r) - Math.max(0, y - r) + 1;
            long s = 0, q = 0;
            for (int x = -r; x < w; x++) {
                if (x + r < w) { s += sum[x + r]; q += sq[x + r]; }
                if (x - r - 1 >= 0) { s -= sum[x - r - 1]; q -= sq[x - r - 1]; }
                if (x < 0) continue;
                double n = (double) rows * (Math.min(w - 1, x + r) - Math.max(0, x - r) + 1);
                double mean = s / n, dev = Math.sqrt(Math.max(0, q / n - mean * mean));
                int v = gray[y * w + x];
                ink[y * w + x] = v < mean * (1 + 0.2 * (dev / 128 - 1)) && v < mean - 12;
            }
        }
        return ink;
    }

    /** Removes dust, ruled lines and borders. */
    private static void clean(boolean[] ink, int w, int h) {
        boolean[] seen = new boolean[w * h];
        int[] q = new int[w * h];
        for (int start = 0; start < w * h; start++) {
            if (!ink[start] || seen[start]) continue;
            int head = 0, tail = 0, x0 = w, x1 = 0, y0 = h, y1 = 0;
            q[tail++] = start;
            seen[start] = true;
            while (head < tail) {
                int p = q[head++], x = p % w, y = p / w;
                x0 = Math.min(x0, x); x1 = Math.max(x1, x + 1);
                y0 = Math.min(y0, y); y1 = Math.max(y1, y + 1);
                for (int dy = -1; dy <= 1; dy++)
                    for (int dx = -1; dx <= 1; dx++) {
                        int nx = x + dx, ny = y + dy;
                        if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue;
                        int n = ny * w + nx;
                        if (ink[n] && !seen[n]) { seen[n] = true; q[tail++] = n; }
                    }
            }
            int bw = x1 - x0, bh = y1 - y0;
            boolean dust = tail <= 6;
            boolean rule = (bw > w / 5 && bh < Math.max(8, bw / 25)) || (bh > h / 10 && bw < Math.max(8, bh / 25));
            boolean frame = (bw > w / 3 || bh > h / 3) && tail < (long) bw * bh / 20;
            if (dust || rule || frame) for (int i = 0; i < tail; i++) ink[q[i]] = false;
        }
    }

    /** The tilt in degrees at which the rows of ink are sharpest. */
    static double skew(boolean[] ink, int w, int h) {
        int count = 0;
        for (boolean b : ink) if (b) count++;
        if (count < 100) return 0;
        int step = Math.max(1, count / 40000), n = 0, k = 0;
        int[] xs = new int[count / step + 1], ys = new int[count / step + 1];
        for (int i = 0; i < w * h; i++)
            if (ink[i] && k++ % step == 0) { xs[n] = i % w; ys[n] = i / w; n++; }
        double best = 0, bestScore = -1;
        int pad = w / 4 + 1;
        int[] rows = new int[h + 2 * pad];
        for (int a = -28; a <= 28; a++) {
            double angle = a * 0.25, t = Math.tan(Math.toRadians(angle));
            java.util.Arrays.fill(rows, 0);
            for (int i = 0; i < n; i++) rows[(int) Math.round(ys[i] - (xs[i] - w / 2) * t) + pad]++;
            double score = 0;
            for (int v : rows) score += (double) v * v;
            if (score > bestScore) { bestScore = score; best = angle; }
        }
        return best;
    }

    private static boolean[] rotate(boolean[] ink, int w, int h, double angle) {
        double c = Math.cos(Math.toRadians(angle)), s = Math.sin(Math.toRadians(angle));
        boolean[] out = new boolean[w * h];
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
                double dx = x - w / 2.0, dy = y - h / 2.0;
                int sx = (int) Math.round(w / 2.0 + dx * c - dy * s), sy = (int) Math.round(h / 2.0 + dx * s + dy * c);
                if (sx >= 0 && sy >= 0 && sx < w && sy < h) out[y * w + x] = ink[sy * w + sx];
            }
        return out;
    }

    /** A typical height of text: the middle height of runs of inked rows in narrow strips. */
    private static int letterHeight(boolean[] ink, int w, int h) {
        List<Integer> runs = new ArrayList<Integer>();
        int strip = Math.max(20, w / 12);
        for (int x0 = 0; x0 < w; x0 += strip) {
            int run = 0;
            for (int y = 0; y <= h; y++) {
                boolean any = false;
                for (int x = x0; y < h && x < Math.min(w, x0 + strip) && !any; x++) any = ink[y * w + x];
                if (any) run++;
                else {
                    if (run > 8) runs.add(run);
                    run = 0;
                }
            }
        }
        if (runs.isEmpty()) return 30;
        Collections.sort(runs);
        return runs.get(runs.size() / 2);
    }

    /** Recursive cutting along empty gutters. box = {x0, y0, x1, y1}. */
    private static void split(boolean[] ink, int w, int[] box, int lh, List<Block> out, int depth) {
        final boolean[] colUsed = new boolean[box[2] - box[0]], rowUsed = new boolean[box[3] - box[1]];
        int x0 = box[2], y0 = box[3], x1 = box[0], y1 = box[1];
        for (int y = box[1]; y < box[3]; y++)
            for (int x = box[0]; x < box[2]; x++)
                if (ink[y * w + x]) {
                    colUsed[x - box[0]] = true;
                    rowUsed[y - box[1]] = true;
                    x0 = Math.min(x0, x); x1 = Math.max(x1, x + 1);
                    y0 = Math.min(y0, y); y1 = Math.max(y1, y + 1);
                }
        if (x1 <= x0 || y1 - y0 < 8) return;
        if (depth < 8) {
            // columns: a wide empty strip in a tall block, both sides wide enough to be columns
            if (y1 - y0 > lh * 3) {
                int[] g = widestGap(colUsed, x0 - box[0], x1 - box[0]);
                int at = box[0] + (g[0] + g[1]) / 2;
                if (g[1] - g[0] >= Math.max(lh * 3 / 4, 20) && at - x0 > lh * 4 && x1 - at > lh * 4) {
                    split(ink, w, new int[]{at, y0, x1, y1}, lh, out, depth + 1);   // right one is read first
                    split(ink, w, new int[]{x0, y0, at, y1}, lh, out, depth + 1);
                    return;
                }
            }
            // a large space between rows: headline and body
            int[] g = widestGap(rowUsed, y0 - box[1], y1 - box[1]);
            if (g[1] - g[0] >= lh * 3 / 4) {
                int at = box[1] + (g[0] + g[1]) / 2;
                split(ink, w, new int[]{x0, y0, x1, at}, lh, out, depth + 1);
                split(ink, w, new int[]{x0, at, x1, y1}, lh, out, depth + 1);
                return;
            }
        }
        int m = 6, bw = x1 - x0 + 2 * m, bh = y1 - y0 + 2 * m;
        boolean[] crop = new boolean[bw * bh];
        for (int y = y0; y < y1; y++) System.arraycopy(ink, y * w + x0, crop, (y - y0 + m) * bw + m, x1 - x0);
        out.add(new Block(crop, bw, bh));
    }

    private static int[] widestGap(boolean[] used, int from, int to) {
        int[] best = {0, 0};
        for (int i = from; i < to; i++) {
            if (used[i]) continue;
            int s = i;
            while (i < to && !used[i]) i++;
            if (i - s > best[1] - best[0]) best = new int[]{s, i};
        }
        return best;
    }
}
