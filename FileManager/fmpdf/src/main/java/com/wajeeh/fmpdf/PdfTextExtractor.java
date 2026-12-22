package com.wajeeh.fmpdf;

import java.text.Bidi;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Reads the text of a page. The page content is a list of drawing commands; this follows the position of every letter
 * (font size, matrices, spaces between words and lines) and puts the letters in reading order: the order in which the
 * page draws them, with a new line when the position moves down, and a space when there is a gap.
 */
public final class PdfTextExtractor {

    private final PdfDocument doc;
    private final Map<PdfDict, PdfFont> fonts = new IdentityHashMap<PdfDict, PdfFont>();

    public PdfTextExtractor(PdfDocument doc) {
        this.doc = doc;
    }

    private static final class State implements Cloneable {
        double[] ctm = {1, 0, 0, 1, 0, 0};
        PdfFont font;
        double fontSize = 1, tc = 0, tw = 0, th = 1, tl = 0, rise = 0;

        State copy() {
            State s = new State();
            s.ctm = ctm.clone();
            s.font = font;
            s.fontSize = fontSize;
            s.tc = tc;
            s.tw = tw;
            s.th = th;
            s.tl = tl;
            s.rise = rise;
            return s;
        }
    }

    /** Collects the letters of one page in reading order. */
    private final class Page implements PdfFont.Sink {
        final StringBuilder out = new StringBuilder();
        boolean havePrev = false;
        double prevEndX, prevY, prevSize;
        // while drawing one string
        double curX, curY, curSize;
        State st;
        double[] tm = {1, 0, 0, 1, 0, 0}, tlm = {1, 0, 0, 1, 0, 0};

        void newLine() {
            tlm = tm.clone();
        }

        @Override public void glyph(String text, double w1000, boolean isSpace) {
            double[] trm = mul(new double[]{st.fontSize * st.th, 0, 0, st.fontSize, 0, st.rise}, mul(tm, st.ctm));
            double x0 = trm[4], y0 = trm[5];
            double size = Math.hypot(trm[2], trm[3]);
            double adv = (w1000 / 1000.0 * st.fontSize + st.tc + (isSpace ? st.tw : 0)) * st.th;
            tm = mul(new double[]{1, 0, 0, 1, adv, 0}, tm);
            double[] trm2 = mul(new double[]{st.fontSize * st.th, 0, 0, st.fontSize, 0, st.rise}, mul(tm, st.ctm));
            double x1 = trm2[4];
            if (text.length() == 0) {
                prevEndX = Math.max(prevEndX, x1);   // a letter without text still takes room
                return;
            }
            if (size < 0.01) size = Math.max(0.01, Math.abs(st.fontSize));
            if (havePrev) {
                double ref = Math.max(size, prevSize);
                double dy = y0 - prevY;
                double gap = x0 - prevEndX;
                if (Math.abs(dy) > 0.5 * ref) {
                    trimSpaces();
                    out.append(dy < -1.9 * ref ? "\n\n" : "\n");
                } else if (gap < -ref) {
                    trimSpaces();
                    out.append('\n');
                } else if (gap > 0.2 * ref && out.length() > 0 && !Character.isWhitespace(out.charAt(out.length() - 1))
                        && !Character.isWhitespace(text.charAt(0))) {
                    out.append(' ');
                }
            }
            out.append(text);
            havePrev = true;
            prevEndX = x1;
            prevY = y0;
            prevSize = size;
        }

        void trimSpaces() {
            int n = out.length();
            while (n > 0 && out.charAt(n - 1) == ' ') n--;
            out.setLength(n);
        }
    }

    static double[] mul(double[] a, double[] b) {
        return new double[]{
                a[0] * b[0] + a[1] * b[2], a[0] * b[1] + a[1] * b[3],
                a[2] * b[0] + a[3] * b[2], a[2] * b[1] + a[3] * b[3],
                a[4] * b[0] + a[5] * b[2] + b[4], a[4] * b[1] + a[5] * b[3] + b[5]};
    }

    // ------------------------------------------------------------------ one page

    /** The text of a page (0 is the first). Never throws for damaged content: gives what could be read. */
    public String pageText(int index) {
        Page pg = new Page();
        try {
            PdfDict page = doc.page(index);
            PdfDict res = doc.asDict(doc.inherited(page, "Resources"));
            byte[] content = pageContent(page);
            run(pg, content, res, new State(), 0, new HashSet<Integer>());
        } catch (RuntimeException e) {
            // keep what we have
        }
        return finish(pg.out.toString());
    }

    private byte[] pageContent(PdfDict page) {
        Object c = doc.resolve(page.get("Contents"));
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        List<Object> parts = new ArrayList<Object>();
        if (c instanceof List) parts.addAll((List<?>) c);
        else if (c != null) parts.add(c);
        for (Object p : parts) {
            PdfStream s = doc.asStream(p);
            if (s == null) continue;
            try {
                byte[] d = doc.decodedBytes(s);
                bo.write(d, 0, d.length);
                bo.write('\n');
            } catch (PdfException e) {
                // a stream that cannot be read is skipped
            }
        }
        return bo.toByteArray();
    }

    private PdfFont fontFor(PdfDict res, String name) {
        if (res == null) return null;
        PdfDict fonts = doc.asDict(res.get("Font"));
        if (fonts == null) return null;
        PdfDict fd = doc.asDict(fonts.get(name));
        if (fd == null) return null;
        PdfFont f = this.fonts.get(fd);
        if (f == null) {
            f = PdfFont.load(doc, fd);
            this.fonts.put(fd, f);
        }
        return f;
    }

    private static double num(Object o) {
        return o instanceof Number ? ((Number) o).doubleValue() : 0;
    }

    private void run(Page pg, byte[] content, PdfDict res, State start, int depth, Set<Integer> formStack) {
        PdfParser p = PdfParser.of(content);
        List<Object> args = new ArrayList<Object>();
        List<State> stack = new ArrayList<State>();
        State st = start.copy();
        pg.st = st;
        while (true) {
            Object t = p.nextToken();
            if (t == PdfParser.EOF) break;
            if (!(t instanceof PdfParser.Op)) {
                args.add(t);
                if (args.size() > 64) args.remove(0);
                continue;
            }
            String op = ((PdfParser.Op) t).name;
            int n = args.size();
            switch (op) {
                case "q":
                    stack.add(st.copy());
                    break;
                case "Q":
                    if (!stack.isEmpty()) {
                        st = stack.remove(stack.size() - 1);
                        pg.st = st;
                    }
                    break;
                case "cm":
                    if (n >= 6) st.ctm = mul(new double[]{num(args.get(n - 6)), num(args.get(n - 5)), num(args.get(n - 4)),
                            num(args.get(n - 3)), num(args.get(n - 2)), num(args.get(n - 1))}, st.ctm);
                    break;
                case "BT":
                    pg.tm = new double[]{1, 0, 0, 1, 0, 0};
                    pg.tlm = new double[]{1, 0, 0, 1, 0, 0};
                    break;
                case "Tf":
                    if (n >= 2 && args.get(n - 2) instanceof PdfName) {
                        st.font = fontFor(res, ((PdfName) args.get(n - 2)).value);
                        st.fontSize = num(args.get(n - 1));
                    }
                    break;
                case "Tc":
                    if (n >= 1) st.tc = num(args.get(n - 1));
                    break;
                case "Tw":
                    if (n >= 1) st.tw = num(args.get(n - 1));
                    break;
                case "Tz":
                    if (n >= 1) st.th = num(args.get(n - 1)) / 100.0;
                    break;
                case "TL":
                    if (n >= 1) st.tl = num(args.get(n - 1));
                    break;
                case "Ts":
                    if (n >= 1) st.rise = num(args.get(n - 1));
                    break;
                case "Td":
                    if (n >= 2) {
                        pg.tlm = mul(new double[]{1, 0, 0, 1, num(args.get(n - 2)), num(args.get(n - 1))}, pg.tlm);
                        pg.tm = pg.tlm.clone();
                    }
                    break;
                case "TD":
                    if (n >= 2) {
                        st.tl = -num(args.get(n - 1));
                        pg.tlm = mul(new double[]{1, 0, 0, 1, num(args.get(n - 2)), num(args.get(n - 1))}, pg.tlm);
                        pg.tm = pg.tlm.clone();
                    }
                    break;
                case "Tm":
                    if (n >= 6) {
                        pg.tm = new double[]{num(args.get(n - 6)), num(args.get(n - 5)), num(args.get(n - 4)),
                                num(args.get(n - 3)), num(args.get(n - 2)), num(args.get(n - 1))};
                        pg.tlm = pg.tm.clone();
                    }
                    break;
                case "T*":
                    pg.tlm = mul(new double[]{1, 0, 0, 1, 0, -st.tl}, pg.tlm);
                    pg.tm = pg.tlm.clone();
                    break;
                case "Tj":
                    if (n >= 1 && args.get(n - 1) instanceof PdfString) show(pg, st, ((PdfString) args.get(n - 1)).bytes);
                    break;
                case "'":
                    pg.tlm = mul(new double[]{1, 0, 0, 1, 0, -st.tl}, pg.tlm);
                    pg.tm = pg.tlm.clone();
                    if (n >= 1 && args.get(n - 1) instanceof PdfString) show(pg, st, ((PdfString) args.get(n - 1)).bytes);
                    break;
                case "\"":
                    if (n >= 3) {
                        st.tw = num(args.get(n - 3));
                        st.tc = num(args.get(n - 2));
                    }
                    pg.tlm = mul(new double[]{1, 0, 0, 1, 0, -st.tl}, pg.tlm);
                    pg.tm = pg.tlm.clone();
                    if (n >= 1 && args.get(n - 1) instanceof PdfString) show(pg, st, ((PdfString) args.get(n - 1)).bytes);
                    break;
                case "TJ":
                    if (n >= 1 && args.get(n - 1) instanceof List) {
                        for (Object o : (List<?>) args.get(n - 1)) {
                            if (o instanceof PdfString) {
                                show(pg, st, ((PdfString) o).bytes);
                            } else if (o instanceof Number) {
                                double tx = -((Number) o).doubleValue() / 1000.0 * st.fontSize * st.th;
                                pg.tm = mul(new double[]{1, 0, 0, 1, tx, 0}, pg.tm);
                            }
                        }
                    }
                    break;
                case "Do":
                    if (n >= 1 && args.get(n - 1) instanceof PdfName && depth < 8) form(pg, st, res, ((PdfName) args.get(n - 1)).value, depth, formStack);
                    break;
                case "BI":
                    skipInlineImage(p);
                    break;
                default:
                    break;
            }
            args.clear();
        }
        pg.st = start;
    }

    private void show(Page pg, State st, byte[] s) {
        pg.st = st;
        if (st.font == null) {
            // no font chosen: show the bytes as Latin-1
            for (byte x : s) pg.glyph((x & 0xFF) >= 32 ? String.valueOf((char) (x & 0xFF)) : "", 500, x == 32);
            return;
        }
        st.font.decode(s, pg);
    }

    private void form(Page pg, State st, PdfDict res, String name, int depth, Set<Integer> formStack) {
        if (res == null) return;
        PdfDict xo = doc.asDict(res.get("XObject"));
        if (xo == null) return;
        Object ref = xo.get(name);
        PdfStream fs = doc.asStream(ref);
        if (fs == null) return;
        Object sub = doc.resolve(fs.dict.get("Subtype"));
        if (!(sub instanceof PdfName) || !((PdfName) sub).value.equals("Form")) return;
        int id = ref instanceof PdfRef ? ((PdfRef) ref).num : System.identityHashCode(fs);
        if (!formStack.add(id)) return;
        try {
            State inner = st.copy();
            List<Object> m = doc.asArray(fs.dict.get("Matrix"));
            if (m != null && m.size() >= 6) {
                inner.ctm = mul(new double[]{doc.doubleValue(m.get(0), 1), doc.doubleValue(m.get(1), 0), doc.doubleValue(m.get(2), 0),
                        doc.doubleValue(m.get(3), 1), doc.doubleValue(m.get(4), 0), doc.doubleValue(m.get(5), 0)}, inner.ctm);
            }
            PdfDict fres = doc.asDict(fs.dict.get("Resources"));
            double[] saveTm = pg.tm, saveTlm = pg.tlm;
            State savedSt = pg.st;
            byte[] data = doc.decodedBytes(fs);
            run(pg, data, fres != null ? fres : res, inner, depth + 1, formStack);
            pg.tm = saveTm;
            pg.tlm = saveTlm;
            pg.st = savedSt;
        } catch (PdfException e) {
            // a form that cannot be read is skipped
        } finally {
            formStack.remove(id);
        }
    }

    /** After "BI": key / value pairs, then "ID", the picture data, and "EI". Moves the parser behind "EI". */
    private void skipInlineImage(PdfParser p) {
        while (true) {
            Object t = p.nextToken();
            if (t == PdfParser.EOF) return;
            if (t instanceof PdfParser.Op && ((PdfParser.Op) t).name.equals("ID")) break;
        }
        int i = p.pos + 1;   // one white space follows ID
        int n = p.limit;
        while (i + 2 < n) {
            if (p.b.get(i) == 'E' && p.b.get(i + 1) == 'I' && PdfParser.isWs(p.b.get(i - 1) & 0xFF)
                    && (i + 2 >= n || PdfParser.isWs(p.b.get(i + 2) & 0xFF))) {
                p.pos = i + 2;
                return;
            }
            i++;
        }
        p.pos = n;
    }

    // ------------------------------------------------------------------ cleaning

    private static boolean isPresentationForm(char c) {
        return (c >= 0xFB00 && c <= 0xFB06) || (c >= 0xFB50 && c <= 0xFDFF) || (c >= 0xFE70 && c <= 0xFEFF);
    }

    private static boolean isRtl(char c) {
        byte d = Character.getDirectionality(c);
        return d == Character.DIRECTIONALITY_RIGHT_TO_LEFT || d == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC;
    }

    /** Presentation forms to normal letters, right to left text to reading order, spaces and empty lines tidied. */
    static String finish(String raw) {
        StringBuilder norm = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (isPresentationForm(c)) norm.append(Normalizer.normalize(String.valueOf(c), Normalizer.Form.NFKC));
            else if (c == '\u00A0' || c == '\u0000') norm.append(' ');
            else norm.append(c);
        }
        String[] lines = norm.toString().split("\n", -1);
        StringBuilder out = new StringBuilder();
        int blank = 0;
        for (String line : lines) {
            String l = fixDirection(line).replaceAll("[ \\t]+", " ").trim();
            if (l.length() == 0) {
                blank++;
                continue;
            }
            if (out.length() > 0) out.append(blank > 0 ? "\n\n" : "\n");
            blank = 0;
            out.append(l);
        }
        return out.toString();
    }

    /** PDF files keep right to left text in screen order. Reverses every right to left part to get reading order. */
    static String fixDirection(String line) {
        boolean rtl = false;
        for (int i = 0; i < line.length(); i++) if (isRtl(line.charAt(i))) {
            rtl = true;
            break;
        }
        if (!rtl) return line;
        try {
            Bidi bidi = new Bidi(line, Bidi.DIRECTION_LEFT_TO_RIGHT);
            if (bidi.isLeftToRight()) return line;
            StringBuilder sb = new StringBuilder();
            for (int r = 0; r < bidi.getRunCount(); r++) {
                int s = bidi.getRunStart(r), e = bidi.getRunLimit(r);
                String run = line.substring(s, e);
                if ((bidi.getRunLevel(r) & 1) == 1) sb.append(new StringBuilder(run).reverse());
                else sb.append(run);
            }
            return sb.toString();
        } catch (RuntimeException e) {
            return line;
        }
    }
}
