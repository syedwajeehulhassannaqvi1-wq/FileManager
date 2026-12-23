package com.wajeeh.fmpdf;

import java.util.*;

/**
 * Reader for printed Urdu Nastaliq. Nastaliq letters slope and sit on top of each other, so joined words
 * are not cut into letters. Each whole ligature (the joined body with its dots) is matched as one picture,
 * then the Urdu word list chooses between close matches. The caller draws each ligature with a Nastaliq font.
 */
public final class NastaliqOcr {
    private static final String RIGHT = "اأإآدذرزوؤڈڑژےۓ";   // these do not join to the next letter
    private static final String LETTERS = "ابپتٹثجچحخدڈذرڑزژسشصضطظعغفقکگلمنوہھءیےئآںۃؤأ";
    private static final String OTHER = "۔،؟؛:!()۰۱۲۳۴۵۶۷۸۹0123456789";
    private static final int G = 24, M = 12, TOP = 5;

    private static final class Piece {
        int x0 = Integer.MAX_VALUE, y0 = Integer.MAX_VALUE, x1, y1, size;
        int[] dots;   // y * pageWidth + x
    }

    private static final class Shape {
        final float[] body = new float[G * G], marks = new float[M * M];
        double w, h;   // in alef heights
        int above, below;
    }

    private static final class Known {
        String text;
        Shape s;
    }

    private static final class Unit {
        Piece body;
        final List<Piece> marks = new ArrayList<Piece>();
        String[] text;
        double[] cost;
    }

    private final List<Known> known = new ArrayList<Known>();
    private final Map<Integer, List<String[]>> words = new HashMap<Integer, List<String[]>>();   // by ligature count
    private double lastCost = 1e9;

    public NastaliqOcr() {
        for (String word : UrduWords.LIST.split("\\s+")) addWord(word);
    }

    public void addWord(String word) {
        List<String> l = ligatures(word);
        List<String[]> same = words.get(l.size());
        if (same == null) words.put(l.size(), same = new ArrayList<String[]>());
        same.add(l.toArray(new String[0]));
    }

    public static List<String> ligatures(String word) {
        List<String> out = new ArrayList<String>();
        StringBuilder s = new StringBuilder();
        for (char c : word.toCharArray()) {
            boolean alone = c == 'ء' || LETTERS.indexOf(c) < 0 && c != 'ٰ';
            if (alone && s.length() > 0) { out.add(s.toString()); s.setLength(0); }
            s.append(c);
            if (alone || RIGHT.indexOf(c) >= 0) { out.add(s.toString()); s.setLength(0); }
        }
        if (s.length() > 0) out.add(s.toString());
        return out;
    }

    /** Everything the caller has to draw and teach: single letters, all pairs, and the ligatures of the word list. */
    public Set<String> samples() {
        Set<String> out = new LinkedHashSet<String>();
        for (char c : (LETTERS + OTHER).toCharArray()) out.add(String.valueOf(c));
        for (char a : LETTERS.toCharArray()) {
            if (RIGHT.indexOf(a) >= 0 || a == 'ء' || a == 'ں' || a == 'ۃ') continue;
            for (char b : LETTERS.toCharArray()) if (b != 'ء') out.add("" + a + b);
        }
        for (List<String[]> l : words.values())
            for (String[] w : l) out.addAll(Arrays.asList(w));
        return out;
    }

    /** ink is one ligature drawn alone; alef is the height of alef in the same dots. */
    public void teach(String ligature, boolean[] ink, int w, int h, int alef) {
        List<Piece> parts = pieces(ink, w, h);
        if (parts.isEmpty() || alef < 4) return;
        Unit u = new Unit();
        for (Piece p : parts) if (u.body == null || p.size > u.body.size) u.body = p;
        parts.remove(u.body);
        u.marks.addAll(parts);
        Known k = new Known();
        k.text = ligature;
        k.s = shape(u, w, alef);
        known.add(k);
    }

    /** How many words of the text are in the word list: used to pick the better of two readings. */
    public int knownWords(String text) {
        Set<String> list = new HashSet<String>(Arrays.asList(UrduWords.LIST.split("\\s+")));
        int n = 0;
        for (String w : text.split("[\\s۔،؟؛:!()]+")) if (list.contains(w)) n++;
        return n;
    }

    /** Average misfit of the last page or block read: smaller is better. */
    public double lastCost() { return lastCost; }

    public String read(boolean[] ink, int w, int h) {
        lastCost = 1e9;
        if (known.isEmpty()) return "";
        List<Piece> parts = pieces(ink, w, h);
        if (parts.isEmpty() || parts.size() > 5000) return "";
        int alef = alefHeight(parts);
        List<Unit> units = group(parts, alef);
        // the estimate of the text size may be a little off: try near sizes on a few shapes
        double scale = alef, low = 1e18;
        for (double f : new double[]{0.85, 0.93, 1, 1.08, 1.17}) {
            double sum = 0;
            for (int i = 0; i < units.size(); i += Math.max(1, units.size() / 25)) {
                match(units.get(i), w, alef * f);
                sum += units.get(i).cost[0];
            }
            if (sum < low) { low = sum; scale = alef * f; }
        }
        double total = 0;
        for (Unit u : units) {
            if (Thread.currentThread().isInterrupted()) return "";
            match(u, w, scale);
            total += u.cost[0];
        }
        lastCost = total / units.size();
        StringBuilder out = new StringBuilder();
        for (List<Unit> line : lines(units, h, alef)) {
            Collections.sort(line, new Comparator<Unit>() {   // ligatures overlap, so order by right edge
                @Override public int compare(Unit a, Unit b) { return b.body.x1 - a.body.x1; }
            });
            out.append(spell(line, alef)).append('\n');
        }
        return out.toString().trim();
    }

    private static int alefHeight(List<Piece> parts) {
        List<Integer> tall = new ArrayList<Integer>(), all = new ArrayList<Integer>();
        for (Piece p : parts) {
            int w = p.x1 - p.x0, h = p.y1 - p.y0;
            all.add(h);
            if (h > w * 2.5 && h > 10) tall.add(h);
        }
        List<Integer> l = tall.size() >= 3 ? tall : all;
        Collections.sort(l);
        return Math.max(8, l.get(tall.size() >= 3 ? l.size() / 2 : l.size() * 9 / 10));
    }

    /** Gives each dot or small mark to the ligature body over or under which it sits. */
    private static List<Unit> group(List<Piece> parts, int alef) {
        List<Unit> bodies = new ArrayList<Unit>();
        List<Piece> small = new ArrayList<Piece>();
        for (Piece p : parts) {
            if (Math.max(p.x1 - p.x0, p.y1 - p.y0) < alef * 0.45) small.add(p);
            else { Unit u = new Unit(); u.body = p; bodies.add(u); }
        }
        for (Piece p : small) {
            Unit host = null;
            double best = alef * 1.1;
            for (Unit u : bodies) {
                int overlap = Math.min(u.body.x1, p.x1) - Math.max(u.body.x0, p.x0);
                if (overlap <= 0) continue;
                double gap = Math.max(0, Math.max(u.body.y0 - p.y1, p.y0 - u.body.y1));
                double d = gap + 0.3 * (1 - (double) overlap / (p.x1 - p.x0)) * alef;
                if (d < best) { best = d; host = u; }
            }
            if (host != null) host.marks.add(p);
            else if (p.size > alef * alef / 60) { Unit u = new Unit(); u.body = p; bodies.add(u); }   // full stop
        }
        return bodies;
    }

    /** Lines from the profile of ligature middles, so tall strokes reaching into another line do no harm. */
    private static List<List<Unit>> lines(List<Unit> units, int h, int alef) {
        double[] profile = new double[h];
        int r = Math.max(2, alef / 2);
        for (Unit u : units) {
            int mid = (u.body.y0 + u.body.y1) / 2;
            for (int y = Math.max(0, mid - r); y <= Math.min(h - 1, mid + r); y++)
                profile[y] += u.body.size * (1 - Math.abs(y - mid) / (r + 1.0));
        }
        List<Integer> order = new ArrayList<Integer>(), peaks = new ArrayList<Integer>();
        for (int y = 0; y < h; y++) if (profile[y] > 0) order.add(y);
        final double[] p = profile;
        Collections.sort(order, new Comparator<Integer>() {
            @Override public int compare(Integer a, Integer b) { return Double.compare(p[b], p[a]); }
        });
        for (int y : order) {
            boolean near = false;
            for (int q : peaks) if (Math.abs(q - y) < alef * 1.6) near = true;
            if (!near) peaks.add(y);
        }
        Collections.sort(peaks);
        List<List<Unit>> out = new ArrayList<List<Unit>>();
        for (int i = 0; i < peaks.size(); i++) out.add(new ArrayList<Unit>());
        for (Unit u : units) {
            int mid = (u.body.y0 + u.body.y1) / 2, best = 0;
            for (int i = 1; i < peaks.size(); i++) if (Math.abs(peaks.get(i) - mid) < Math.abs(peaks.get(best) - mid)) best = i;
            out.get(best).add(u);
        }
        for (int i = out.size() - 1; i >= 0; i--) if (out.get(i).isEmpty()) out.remove(i);
        return out;
    }

    /** Chooses words: a known word wins over single best shapes when its shapes are nearly as good. */
    private String spell(List<Unit> line, int alef) {
        int n = line.size();
        double[] cost = new double[n + 1];
        String[] text = new String[n + 1];
        Arrays.fill(cost, 1e18);
        cost[0] = 0;
        text[0] = "";
        for (int i = 0; i < n; i++) {
            if (i > 0 && line.get(i - 1).body.x0 - line.get(i).body.x1 > alef * 1.5) text[i] += " ";
            Unit u = line.get(i);
            boolean space = i > 0 && line.get(i - 1).body.x0 - u.body.x1 > alef * 0.3;
            offer(cost, text, i + 1, cost[i] + u.cost[0] + 0.03, text[i], u.text[0], space);
            for (Map.Entry<Integer, List<String[]>> e : words.entrySet()) {
                int len = e.getKey();
                if (i + len > n) continue;
                for (String[] word : e.getValue()) {
                    double c = 0;
                    StringBuilder s = new StringBuilder();
                    int j = 0;
                    for (; j < len; j++) {
                        Unit v = line.get(i + j);
                        if (j > 0 && line.get(i + j - 1).body.x0 - v.body.x1 > alef * 0.9) break;
                        int k = 0;
                        while (k < v.text.length && !word[j].equals(v.text[k])) k++;
                        if (k == v.text.length || v.cost[k] > v.cost[0] * 1.5 + 0.01) break;
                        c += v.cost[k];
                        s.append(word[j]);
                    }
                    if (j == len) offer(cost, text, i + len, cost[i] + c + 0.005, text[i], s.toString(), i > 0);
                }
            }
        }
        return text[n] == null ? "" : text[n].replaceAll(" +", " ").replaceAll(" ([۔،؟؛:!])", "$1").trim();
    }

    private static void offer(double[] cost, String[] text, int at, double c, String before, String add, boolean space) {
        if (c < cost[at]) {
            cost[at] = c;
            text[at] = before + (space ? " " : "") + add;
        }
    }

    private void match(Unit u, int pageWidth, double alef) {
        Shape s = shape(u, pageWidth, alef);
        String[] text = new String[TOP];
        double[] cost = new double[TOP];
        Arrays.fill(cost, 1e9);
        Arrays.fill(text, "");
        for (Known k : known) {
            double w = Math.log((s.w + 0.05) / (k.s.w + 0.05)), h = Math.log((s.h + 0.05) / (k.s.h + 0.05));
            double c = 0.05 * (w * w + h * h)
                    + 0.04 * (Math.min(3, Math.abs(s.above - k.s.above)) + Math.min(3, Math.abs(s.below - k.s.below)));
            for (int i = 0; i < G * G && c < cost[TOP - 1]; i++) {
                float d = s.body[i] - k.s.body[i];
                c += d * d / (G * G);
            }
            for (int i = 0; i < M * M && c < cost[TOP - 1]; i++) {
                float d = s.marks[i] - k.s.marks[i];
                c += 0.6 * d * d / (M * M);
            }
            if (c >= cost[TOP - 1]) continue;
            int at = TOP - 1;
            while (at > 0 && c < cost[at - 1]) { cost[at] = cost[at - 1]; text[at] = text[at - 1]; at--; }
            cost[at] = c;
            text[at] = k.text;
        }
        u.cost = cost;
        u.text = text;
    }

    private static Shape shape(Unit u, int pageWidth, double alef) {
        Shape s = new Shape();
        Piece b = u.body;
        s.w = (b.x1 - b.x0) / alef;
        s.h = (b.y1 - b.y0) / alef;
        fill(s.body, G, b, pageWidth, b.x0, b.y0, b.x1, b.y1);
        int x0 = b.x0, y0 = b.y0, x1 = b.x1, y1 = b.y1;
        for (Piece m : u.marks) {
            x0 = Math.min(x0, m.x0); y0 = Math.min(y0, m.y0);
            x1 = Math.max(x1, m.x1); y1 = Math.max(y1, m.y1);
            if (m.y0 + m.y1 < b.y0 + b.y1) s.above++;
            else s.below++;
        }
        for (Piece m : u.marks) fill(s.marks, M, m, pageWidth, x0, y0, x1, y1);
        return s;
    }

    /** Adds the share of ink that falls in each cell of an n by n grid laid over the box. */
    private static void fill(float[] grid, int n, Piece p, int pageWidth, int x0, int y0, int x1, int y1) {
        double cell = Math.max(1, (double) (x1 - x0) * (y1 - y0) / (n * n));
        for (int d : p.dots) {
            int gx = (d % pageWidth - x0) * n / (x1 - x0), gy = (d / pageWidth - y0) * n / (y1 - y0);
            int i = gy * n + gx;
            grid[i] = (float) Math.min(1, grid[i] + 1 / cell);
        }
    }

    private static List<Piece> pieces(boolean[] ink, int w, int h) {
        boolean[] seen = new boolean[w * h];
        int[] q = new int[w * h];
        List<Piece> out = new ArrayList<Piece>();
        for (int start = 0; start < w * h; start++) {
            if (!ink[start] || seen[start]) continue;
            Piece piece = new Piece();
            int head = 0, tail = 0;
            q[tail++] = start;
            seen[start] = true;
            while (head < tail) {
                int p = q[head++], x = p % w, y = p / w;
                piece.x0 = Math.min(piece.x0, x); piece.x1 = Math.max(piece.x1, x + 1);
                piece.y0 = Math.min(piece.y0, y); piece.y1 = Math.max(piece.y1, y + 1);
                for (int dy = -1; dy <= 1; dy++)
                    for (int dx = -1; dx <= 1; dx++) {
                        int nx = x + dx, ny = y + dy;
                        if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue;
                        int n = ny * w + nx;
                        if (ink[n] && !seen[n]) { seen[n] = true; q[tail++] = n; }
                    }
            }
            if (tail <= 3) continue;
            piece.size = tail;
            piece.dots = Arrays.copyOf(q, tail);
            out.add(piece);
        }
        return out;
    }
}
