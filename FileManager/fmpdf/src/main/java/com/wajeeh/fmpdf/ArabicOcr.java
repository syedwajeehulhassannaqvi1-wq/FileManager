package com.wajeeh.fmpdf;

import java.util.*;

/**
 * Our own reader for printed Arabic and Urdu in pictures (experimental). No third-party code.
 * Works on clean, straight Naskh style print. Nastaliq and handwriting are not supported.
 * The caller draws every letter form with the fonts of the device (teach), then reads page pictures.
 */
public final class ArabicOcr {
    public static final int ISOLATED = 0, INITIAL = 1, MEDIAL = 2, FINAL = 3;
    private static final String DUAL = "بتثجحخسشصضطظعغفقكلمنهيئپٹچکگہھی";
    private static final String RIGHT = "اأإآدذرزوؤةىڈڑژےۓۃں";
    private static final String ALONE = "ء۔،؟؛.:!()٠١٢٣٤٥٦٧٨٩۰۱۲۳۴۵۶۷۸۹0123456789";
    private static final int GW = 16, GH = 16;

    /** One thing the caller has to draw and teach. */
    public static final class Sample {
        public final String draw, text;
        public final int form;
        Sample(String draw, String text, int form) { this.draw = draw; this.text = text; this.form = form; }
    }

    /** The zero width joiner makes the font draw the joined shape of a letter. */
    public static List<Sample> samples() {
        List<Sample> l = new ArrayList<Sample>();
        String z = "\u200D";
        for (char c : (DUAL + RIGHT + ALONE).toCharArray()) {
            String s = String.valueOf(c);
            l.add(new Sample(s, s, ISOLATED));
            if (DUAL.indexOf(c) >= 0) {
                l.add(new Sample(s + z, s, INITIAL));
                l.add(new Sample(z + s + z, s, MEDIAL));
            }
            if (DUAL.indexOf(c) >= 0 || RIGHT.indexOf(c) >= 0) l.add(new Sample(z + s, s, FINAL));
        }
        for (char a : "اأإآ".toCharArray()) {   // lam alef is one shape
            l.add(new Sample("ل" + a, "ل" + a, ISOLATED));
            l.add(new Sample(z + "ل" + a, "ل" + a, FINAL));
        }
        return l;
    }

    private static final class Part {
        int x0 = Integer.MAX_VALUE, y0 = Integer.MAX_VALUE, x1, y1, size;
        final List<int[]> runs = new ArrayList<int[]>();   // {y, xStart, xEnd}
        void run(int y, int a, int b) {
            runs.add(new int[]{y, a, b});
            x0 = Math.min(x0, a); x1 = Math.max(x1, b);
            y0 = Math.min(y0, y); y1 = Math.max(y1, y + 1);
            size += b - a;
        }
        /** Joins single dots side by side into longer runs, which makes cutting much faster. */
        void merge() {
            Collections.sort(runs, new Comparator<int[]>() {
                @Override public int compare(int[] p, int[] q) { return p[0] != q[0] ? p[0] - q[0] : p[1] - q[1]; }
            });
            int n = 0;
            for (int[] r : runs) {
                if (n > 0 && runs.get(n - 1)[0] == r[0] && runs.get(n - 1)[2] == r[1]) runs.get(n - 1)[2] = r[2];
                else runs.set(n++, r);
            }
            runs.subList(n, runs.size()).clear();
        }
    }

    private static final class Shape {
        float[] grid = new float[GW * GH];
        double w, h, top, bottom;   // in units of the line (tallest letter above the baseline)
        int above, below;           // dots and marks
    }

    private static final class Known {
        Shape s;
        String text;
        int form;
    }

    private final List<Known> known = new ArrayList<Known>();

    /** unit is the height of alef above the baseline, in the same dots. */
    public void teach(Sample sample, boolean[] ink, int w, int h, int baseline, int unit) {
        List<Part> parts = components(ink, w, h);
        if (parts.isEmpty() || unit < 4) return;
        Part body = parts.get(0);
        for (Part p : parts) if (p.size > body.size) body = p;
        List<Part> marks = new ArrayList<Part>(parts);
        marks.remove(body);
        Known k = new Known();
        k.s = shape(body, marks, baseline, unit);
        k.text = sample.text;
        k.form = sample.form;
        known.add(k);
    }

    public String read(int[] argb, int w, int h) {
        return read(binarize(argb, w, h), w, h);
    }

    /** Reads a block already made black and white (see PageImage). */
    public String read(boolean[] ink, int w, int h) {
        int[] rows = rows(ink, w, h);
        List<int[]> bands = bands(rows);
        StringBuilder out = new StringBuilder();
        for (int[] b : bands) {
            if (Thread.currentThread().isInterrupted()) break;
            String line = readLine(Arrays.copyOfRange(ink, b[0] * w, b[1] * w), w, b[1] - b[0]);
            if (line.length() > 0) out.append(line).append('\n');
        }
        return out.toString().trim();
    }

    /**
     * True when the page looks like joined (Arabic script) writing: much of the ink is in wide connected
     * shapes. Separate Latin letters are about as wide as they are tall.
     */
    public static boolean looksJoined(int[] argb, int w, int h) {
        long wide = 0, all = 0;
        for (Part p : components(binarize(argb, w, h), w, h)) {
            int pw = p.x1 - p.x0, ph = p.y1 - p.y0;
            if (pw > w / 2) continue;   // ruled lines and borders
            all += p.size;
            if (pw > ph * 1.5 && ph > 8) wide += p.size;
        }
        return all > 0 && wide > all * 0.3;
    }

    private static int[] rows(boolean[] ink, int w, int h) {
        int[] r = new int[h];
        for (int i = 0; i < w * h; i++) if (ink[i]) r[i / w]++;
        return r;
    }

    /** Lines of text; thin bands (only dots) are joined to the nearest line. */
    private static List<int[]> bands(int[] rows) {
        List<int[]> l = new ArrayList<int[]>();
        int y = 0;
        while (y < rows.length) {
            while (y < rows.length && rows[y] == 0) y++;
            int top = y;
            while (y < rows.length && rows[y] > 0) y++;
            if (y > top) l.add(new int[]{top, y});
        }
        int max = 0;
        for (int[] b : l) max = Math.max(max, b[1] - b[0]);
        for (int i = 0; i < l.size(); i++) {
            int[] b = l.get(i);
            int height = b[1] - b[0];
            if (height >= max * 0.35) continue;
            int up = i > 0 ? b[0] - l.get(i - 1)[1] : Integer.MAX_VALUE;
            int down = i + 1 < l.size() ? l.get(i + 1)[0] - b[1] : Integer.MAX_VALUE;
            if (Math.min(up, down) > max * 0.3) continue;
            if (up < down) l.get(i - 1)[1] = b[1];
            else l.get(i + 1)[0] = b[0];
            l.remove(i--);
        }
        return l;
    }

    private static final class Word {
        Part body;
        final List<Part> marks = new ArrayList<Part>();
    }

    private String readLine(boolean[] ink, int w, int h) {
        if (h < 10) return "";
        int[] rows = rows(ink, w, h);
        int base = 0;
        for (int y = 1; y < h; y++) if (rows[y] > rows[base]) base = y;
        List<Part> parts = components(ink, w, h);
        if (parts.size() > 1500) return "";   // a picture, not text
        int unit = 0;
        for (Part p : parts) if (p.y1 > base - 3 && p.y1 - p.y0 > 6) unit = Math.max(unit, base - p.y0);
        if (unit < 8) return "";

        // big shapes and shapes on the baseline are letters; small ones over or under them are dots and marks
        Collections.sort(parts, new Comparator<Part>() {
            @Override public int compare(Part a, Part b) { return b.size - a.size; }
        });
        List<Word> words = new ArrayList<Word>();
        for (Part p : parts) {
            if (p.size < unit * unit / 200) continue;   // dust
            Word host = null;
            int best = 0;
            boolean small = p.y1 - p.y0 < unit * 0.6 && p.x1 - p.x0 < unit * 0.8;
            if (small) {
                for (Word word : words) {
                    int o = Math.min(word.body.x1, p.x1) - Math.max(word.body.x0, p.x0);
                    if (o > best && o * 3 > Math.min(p.x1 - p.x0, word.body.x1 - word.body.x0)) { best = o; host = word; }
                }
            }
            if (host != null) host.marks.add(p);
            else {
                Word word = new Word();
                word.body = p;
                words.add(word);
            }
        }
        Collections.sort(words, new Comparator<Word>() {   // right to left
            @Override public int compare(Word a, Word b) { return (b.body.x0 + b.body.x1) - (a.body.x0 + a.body.x1); }
        });
        int stroke = stroke(ink, w, h);
        StringBuilder s = new StringBuilder();
        int left = -1;
        for (Word word : words) {
            if (left >= 0 && left - word.body.x1 > unit * 0.32) s.append(' ');
            s.append(readWord(word, base, unit, stroke));
            left = word.body.x0;
        }
        return digitsLeftToRight(s.toString().trim());
    }

    /** Cuts a joined shape where the line is thin and keeps the cutting that fits the known letters best. */
    private String readWord(Word word, int base, int unit, int stroke) {
        Part body = word.body;
        int width = body.x1 - body.x0;
        int[] col = new int[width];
        for (int[] r : body.runs) for (int x = r[1]; x < r[2]; x++) col[x - body.x0]++;
        List<Integer> cuts = new ArrayList<Integer>();   // from right to left
        cuts.add(body.x1);
        int gap = Math.max(2, unit / 10);
        // one cut in every thin stretch, more when the stretch is long
        for (int x = width - 1; x > 0; ) {
            if (col[x] > stroke * 3 / 2 + 1) { x--; continue; }
            int end = x;
            while (x > 0 && col[x] <= stroke * 3 / 2 + 1) x--;
            int len = end - x, pieces = 1 + len / (gap * 2);
            for (int i = 0; i < pieces; i++) {
                int at = body.x0 + end - (2 * i + 1) * len / (2 * pieces);
                if (at > body.x0 + gap && cuts.get(cuts.size() - 1) - at >= gap) cuts.add(at);
            }
        }
        cuts.add(body.x0);
        int n = cuts.size();
        double[] cost = new double[n];
        String[] text = new String[n];
        Arrays.fill(cost, 1e18);
        cost[0] = 0;
        text[0] = "";
        for (int to = 1; to < n; to++) {
            for (int from = to - 1; from >= 0; from--) {
                int a = cuts.get(to), b = cuts.get(from);
                if (b - a > unit * 3 || (from > 0 && to - from > 14)) break;
                if (cost[from] >= 1e18) continue;
                Part piece = from == 0 && to == n - 1 ? body : slice(body, a, b);
                if (piece == null) continue;
                List<Part> marks = new ArrayList<Part>();
                for (Part m : word.marks) {
                    int mid = (m.x0 + m.x1) / 2;
                    if ((mid >= a || to == n - 1) && (mid < b || from == 0)) marks.add(m);
                }
                int form = from == 0 ? (to == n - 1 ? ISOLATED : INITIAL) : (to == n - 1 ? FINAL : MEDIAL);
                Shape s = shape(piece, marks, base, unit);
                Known k = best(s, form);
                if (k == null) continue;
                double c = cost[from] + distance(s, k.s, 1e9) * ((double) (b - a) / unit + 0.3) + 0.012;
                if (c < cost[to]) {
                    cost[to] = c;
                    text[to] = text[from] + k.text;
                }
            }
        }
        return text[n - 1] == null ? "" : text[n - 1];
    }

    private Known best(Shape s, int form) {
        Known found = null;
        double low = 1e9;
        for (Known k : known) {
            if (k.form != form) continue;
            double d = distance(s, k.s, low);
            if (d < low) { low = d; found = k; }
        }
        return found;
    }

    private static double distance(Shape a, Shape b, double limit) {
        double w = a.w - b.w, h = a.h - b.h, t = a.top - b.top, u = a.bottom - b.bottom;
        double c = 0.3 * (w * w + h * h + t * t + u * u)
                + 0.2 * (Math.abs(a.above - b.above) + Math.abs(a.below - b.below));
        for (int i = 0; i < GW * GH && c < limit; i++) {
            double d = a.grid[i] - b.grid[i];
            c += d * d / (GW * GH);
        }
        return c;
    }

    private static Shape shape(Part body, List<Part> marks, int base, int unit) {
        int x0 = body.x0, y0 = body.y0, x1 = body.x1, y1 = body.y1;
        Shape s = new Shape();
        for (Part m : marks) {
            x0 = Math.min(x0, m.x0); y0 = Math.min(y0, m.y0);
            x1 = Math.max(x1, m.x1); y1 = Math.max(y1, m.y1);
            if (m.y0 + m.y1 < body.y0 + body.y1) s.above++;
            else s.below++;
        }
        int w = x1 - x0, h = y1 - y0;
        boolean[] ink = new boolean[w * h];
        List<Part> all = new ArrayList<Part>(marks);
        all.add(body);
        for (Part p : all)
            for (int[] r : p.runs) Arrays.fill(ink, (r[0] - y0) * w + r[1] - x0, (r[0] - y0) * w + r[2] - x0, true);
        for (int y = 0; y < GH; y++) {
            for (int x = 0; x < GW; x++) {
                int n = 0;
                for (int j = 0; j < 3; j++)
                    for (int i = 0; i < 3; i++)
                        if (ink[(y * 3 + j) * h / (GH * 3) * w + (x * 3 + i) * w / (GW * 3)]) n++;
                s.grid[y * GW + x] = n / 9f;
            }
        }
        s.w = (double) w / unit;
        s.h = (double) h / unit;
        s.top = (double) (base - y0) / unit;
        s.bottom = (double) (base - y1) / unit;
        return s;
    }

    private static Part slice(Part p, int from, int to) {
        Part q = new Part();
        for (int[] r : p.runs) {
            int a = Math.max(r[1], from), b = Math.min(r[2], to);
            if (a < b) q.run(r[0], a, b);
        }
        return q.size == 0 ? null : q;
    }

    /** The usual thickness of the pen: the most frequent height of a vertical piece of ink. */
    private static int stroke(boolean[] ink, int w, int h) {
        int[] count = new int[h + 1];
        for (int x = 0; x < w; x++) {
            int n = 0;
            for (int y = 0; y <= h; y++) {
                if (y < h && ink[y * w + x]) n++;
                else if (n > 0) { count[n]++; n = 0; }
            }
        }
        int best = 1;
        for (int i = 2; i <= h; i++) if (count[i] > count[best]) best = i;
        return best;
    }

    private static String digitsLeftToRight(String s) {
        char[] c = s.toCharArray();
        for (int i = 0; i < c.length; ) {
            int j = i;
            while (j < c.length && Character.isDigit(c[j])) j++;
            for (int a = i, b = j - 1; a < b; a++, b--) { char t = c[a]; c[a] = c[b]; c[b] = t; }
            i = Math.max(j, i + 1);
        }
        return new String(c);
    }

    private static boolean[] binarize(int[] argb, int w, int h) {
        int[] hist = new int[256], gray = new int[w * h];
        long sum = 0;
        for (int i = 0; i < w * h; i++) {
            int p = argb[i];
            gray[i] = (((p >> 16) & 255) * 3 + ((p >> 8) & 255) * 6 + (p & 255)) / 10;
            hist[gray[i]]++;
            sum += gray[i];
        }
        long n = 0, part = 0;
        double top = 0;
        int limit = -1;
        for (int v = 0; v < 256; v++) {
            n += hist[v];
            part += (long) v * hist[v];
            long rest = (long) w * h - n;
            if (n == 0 || rest == 0) continue;
            double d = (double) part / n - (double) (sum - part) / rest;
            if (d * d * n * rest > top) { top = d * d * n * rest; limit = v; }
        }
        boolean[] ink = new boolean[w * h];
        for (int i = 0; i < w * h; i++) ink[i] = gray[i] <= limit;
        return ink;
    }

    private static List<Part> components(boolean[] ink, int w, int h) {
        boolean[] seen = new boolean[w * h];
        int[] stack = new int[w * h];
        List<Part> out = new ArrayList<Part>();
        for (int s = 0; s < w * h; s++) {
            if (!ink[s] || seen[s]) continue;
            Part part = new Part();
            int n = 0;
            stack[n++] = s;
            seen[s] = true;
            while (n > 0) {
                int p = stack[--n], x = p % w, y = p / w;
                part.run(y, x, x + 1);
                for (int dy = -1; dy <= 1; dy++)
                    for (int dx = -1; dx <= 1; dx++) {
                        int nx = x + dx, ny = y + dy;
                        if (nx < 0 || ny < 0 || nx >= w || ny >= h || seen[ny * w + nx] || !ink[ny * w + nx]) continue;
                        seen[ny * w + nx] = true;
                        stack[n++] = ny * w + nx;
                    }
            }
            part.merge();
            out.add(part);
        }
        return out;
    }
}
