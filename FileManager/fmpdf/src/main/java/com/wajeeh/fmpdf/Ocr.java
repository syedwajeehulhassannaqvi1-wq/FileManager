package com.wajeeh.fmpdf;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Our own small reader for printed text in pictures (English letters, digits, punctuation).
 * The caller draws example letters with the fonts of the device (teach), then reads page pictures.
 * For straight, clean, printed pages. Arabic and Urdu are read by ArabicOcr. Not for handwriting or tilted pages.
 */
public final class Ocr {

    public static final String CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789.,:;!?'-()/%&+=@#$";

    private static final int GW = 16, GH = 20;

    private static final class Glyph {
        char c;
        float[] grid;
        int pieces;                   // separate parts: 2 for i, 1 for l
        double aspect, top, bottom;   // top and bottom above the baseline, in capital letter heights
    }

    private static final class Box {
        int x0, y0, x1, y1;           // x1, y1 are outside the box
        final List<int[]> runs = new ArrayList<int[]>();   // {y, xStart, xEnd}

        void add(Box o) {
            x0 = Math.min(x0, o.x0);
            y0 = Math.min(y0, o.y0);
            x1 = Math.max(x1, o.x1);
            y1 = Math.max(y1, o.y1);
            runs.addAll(o.runs);
        }
    }

    private static final class Match {
        char c;
        double cost = 1e9;
    }

    private final List<Glyph> known = new ArrayList<Glyph>();

    /** One example letter: ink[y * w + x] is true for dark dots, baseline and capHeight in the same dots. */
    public void teach(char c, boolean[] ink, int w, int h, int baseline, int capHeight) {
        List<Box> parts = components(ink, w, h);
        if (parts.isEmpty()) return;
        Box all = parts.get(0);
        for (int i = 1; i < parts.size(); i++) all.add(parts.get(i));
        Glyph g = shape(all, baseline, capHeight);
        g.c = c;
        known.add(g);
    }

    /** Reads a page picture given as ARGB dots (dark text on a light page). */
    public String read(int[] argb, int w, int h) {
        boolean[] ink = binarize(argb, w, h);
        StringBuilder out = new StringBuilder();
        int y = 0;
        int[] rows = new int[h];
        for (int i = 0; i < w * h; i++) if (ink[i]) rows[i / w]++;
        while (y < h) {
            if (Thread.currentThread().isInterrupted()) break;
            while (y < h && rows[y] == 0) y++;
            int top = y;
            while (y < h && rows[y] > 0) y++;
            if (y - top < 6) continue;   // dust
            String line = readLine(Arrays.copyOfRange(ink, top * w, y * w), w, y - top);
            if (line.length() > 0) out.append(line).append('\n');
        }
        return out.toString().trim();
    }

    private String readLine(boolean[] ink, int w, int h) {
        List<Box> boxes = components(ink, w, h);
        Collections.sort(boxes, new Comparator<Box>() {
            @Override public int compare(Box a, Box b) {
                return a.x0 - b.x0;
            }
        });
        // parts above each other belong to one letter (i, j, :, ;, !, ?, =, %)
        List<Box> letters = new ArrayList<Box>();
        for (Box b : boxes) {
            Box last = letters.isEmpty() ? null : letters.get(letters.size() - 1);
            if (last != null && Math.min(last.x1, b.x1) - Math.max(last.x0, b.x0)
                    > 0.5 * Math.min(last.x1 - last.x0, b.x1 - b.x0)) last.add(b);
            else letters.add(b);
        }
        if (letters.isEmpty() || letters.size() > 600) return "";   // a picture, not a line of text
        List<Integer> bottoms = new ArrayList<Integer>();
        for (Box b : letters) bottoms.add(b.y1);
        Collections.sort(bottoms);
        int base = bottoms.get(bottoms.size() / 2);
        List<Integer> heights = new ArrayList<Integer>();
        for (Box b : letters) heights.add(base - b.y0);
        Collections.sort(heights);
        int cap = Math.max(1, heights.get((int) ((heights.size() - 1) * 0.9)));

        StringBuilder s = new StringBuilder();
        int end = -1;
        for (Box b : letters) {
            if ((b.x1 - b.x0) * (b.y1 - b.y0) < cap * cap / 150) continue;   // dust
            if (end >= 0 && b.x0 - end > cap * 0.33) s.append(' ');
            s.append(recognize(b, base, cap, 0));
            end = b.x1;
        }
        String text = s.toString().replace("''", "\"").trim();
        // in many fonts l and I look the same: inside a word with small letters it is an l
        char[] c = text.toCharArray();
        for (int i = 1; i < c.length; i++) {
            if (c[i] == 'I' && Character.isLetter(c[i - 1])
                    && (Character.isLowerCase(c[i - 1]) || (i + 1 < c.length && Character.isLowerCase(c[i + 1])))) c[i] = 'l';
        }
        return new String(c);
    }

    /** One shape; if it fits badly and is wide, it may be letters that touch, so try to cut it. */
    private String recognize(Box b, int base, int cap, int depth) {
        Match m = best(shape(b, base, cap));
        int width = b.x1 - b.x0;
        if (depth < 3 && m.cost > 0.07 && width > cap * 0.7) {
            int[] col = new int[width];
            for (int[] r : b.runs) for (int x = r[1]; x < r[2]; x++) col[x - b.x0]++;
            int cut = -1;
            for (int x = width / 4; x <= width * 3 / 4; x++) if (cut < 0 || col[x] < col[cut]) cut = x;
            if (cut > 0) {
                Box l = part(b, b.x0, b.x0 + cut), r = part(b, b.x0 + cut, b.x1);
                if (l != null && r != null
                        && Math.max(best(shape(l, base, cap)).cost, best(shape(r, base, cap)).cost) < m.cost * 0.8) {
                    return recognize(l, base, cap, depth + 1) + recognize(r, base, cap, depth + 1);
                }
            }
        }
        return m.cost > 0.35 ? "" : String.valueOf(m.c);
    }

    private static Box part(Box b, int from, int to) {
        Box p = null;
        for (int[] r : b.runs) {
            int a = Math.max(r[1], from), z = Math.min(r[2], to);
            if (a >= z) continue;
            Box one = new Box();
            one.x0 = a;
            one.x1 = z;
            one.y0 = r[0];
            one.y1 = r[0] + 1;
            one.runs.add(new int[]{r[0], a, z});
            if (p == null) p = one;
            else p.add(one);
        }
        return p;
    }

    private Match best(Glyph g) {
        Match m = new Match();
        for (Glyph k : known) {
            double a = Math.log(g.aspect / k.aspect), t = g.top - k.top, u = g.bottom - k.bottom;
            double cost = 0.04 * a * a + 0.25 * (t * t + u * u) + 0.12 * Math.abs(g.pieces - k.pieces);
            for (int i = 0; i < GW * GH && cost < m.cost; i++) {
                double d = g.grid[i] - k.grid[i];
                cost += d * d / (GW * GH);
            }
            if (cost < m.cost) {
                m.cost = cost;
                m.c = k.c;
            }
        }
        return m;
    }

    private static Glyph shape(Box b, int base, int cap) {
        int w = b.x1 - b.x0, h = b.y1 - b.y0;
        Glyph g = new Glyph();
        g.aspect = (double) w / h;
        g.top = (double) (base - b.y0) / cap;
        g.bottom = (double) (base - b.y1) / cap;
        boolean[] ink = new boolean[w * h];
        for (int[] r : b.runs) Arrays.fill(ink, (r[0] - b.y0) * w + r[1] - b.x0, (r[0] - b.y0) * w + r[2] - b.x0, true);
        g.pieces = components(ink, w, h).size();
        g.grid = new float[GW * GH];
        for (int y = 0; y < GH; y++) {
            for (int x = 0; x < GW; x++) {
                int n = 0;
                for (int j = 0; j < 3; j++) {
                    for (int i = 0; i < 3; i++) {
                        if (ink[(y * 3 + j) * h / (GH * 3) * w + (x * 3 + i) * w / (GW * 3)]) n++;
                    }
                }
                g.grid[y * GW + x] = n / 9f;
            }
        }
        return g;
    }

    /** Dark or light for every dot, with the limit that separates the two groups best (Otsu's method). */
    private static boolean[] binarize(int[] argb, int w, int h) {
        byte[] gray = new byte[w * h];
        int[] hist = new int[256];
        long sum = 0;
        for (int i = 0; i < w * h; i++) {
            int p = argb[i];
            int v = (((p >> 16) & 255) * 3 + ((p >> 8) & 255) * 6 + (p & 255)) / 10;
            gray[i] = (byte) v;
            hist[v]++;
            sum += v;
        }
        long below = 0, belowSum = 0;
        double bestScore = 0;
        int limit = 0;
        for (int v = 0; v < 256; v++) {
            below += hist[v];
            belowSum += (long) v * hist[v];
            long above = (long) w * h - below;
            if (below == 0 || above == 0) continue;
            double d = (double) belowSum / below - (double) (sum - belowSum) / above;
            double score = d * d * below * above;
            if (score > bestScore) {
                bestScore = score;
                limit = v;
            }
        }
        boolean[] ink = new boolean[w * h];
        for (int i = 0; i < w * h; i++) ink[i] = bestScore > 0 && (gray[i] & 255) <= limit;
        return ink;
    }

    /** Groups of dark dots that touch each other. */
    private static List<Box> components(boolean[] ink, int w, int h) {
        boolean[] seen = new boolean[w * h];
        int[] stack = new int[w * h];
        List<Box> out = new ArrayList<Box>();
        for (int s = 0; s < w * h; s++) {
            if (!ink[s] || seen[s]) continue;
            Box b = new Box();
            b.x0 = w;
            b.y0 = h;
            int n = 0;
            stack[n++] = s;
            seen[s] = true;
            while (n > 0) {
                int p = stack[--n], x = p % w, y = p / w;
                b.x0 = Math.min(b.x0, x);
                b.x1 = Math.max(b.x1, x + 1);
                b.y0 = Math.min(b.y0, y);
                b.y1 = Math.max(b.y1, y + 1);
                b.runs.add(new int[]{y, x, x + 1});
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        int nx = x + dx, ny = y + dy;
                        if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue;
                        int q = ny * w + nx;
                        if (ink[q] && !seen[q]) {
                            seen[q] = true;
                            stack[n++] = q;
                        }
                    }
                }
            }
            out.add(b);
        }
        return out;
    }
}
