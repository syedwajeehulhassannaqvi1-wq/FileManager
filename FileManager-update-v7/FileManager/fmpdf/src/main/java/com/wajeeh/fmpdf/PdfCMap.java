package com.wajeeh.fmpdf;

import java.io.UnsupportedEncodingException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * A character map of a PDF font. Two kinds: ToUnicode (code to Unicode text) and the encoding of a composite font
 * (code to glyph number "CID"). Also tells how many bytes one code of a string has (the "code space").
 */
final class PdfCMap {

    private static final class Range {
        final long lo, hi;
        final String base;            // unicode of the first code (ToUnicode)
        final List<String> list;      // or one text for each code
        final int cid;                // CID of the first code (encoding maps)

        Range(long lo, long hi, String base, List<String> list, int cid) {
            this.lo = lo;
            this.hi = hi;
            this.base = base;
            this.list = list;
            this.cid = cid;
        }
    }

    private final List<long[]> codespaces = new ArrayList<long[]>();   // {length, lo, hi}
    private final Map<Long, String> bfChars = new HashMap<Long, String>();
    private final Map<Long, Integer> cidChars = new HashMap<Long, Integer>();
    private final Map<Integer, TreeMap<Long, Range>> bfRanges = new HashMap<Integer, TreeMap<Long, Range>>();
    private final Map<Integer, TreeMap<Long, Range>> cidRanges = new HashMap<Integer, TreeMap<Long, Range>>();
    boolean identity = false;

    static PdfCMap identity() {
        PdfCMap m = new PdfCMap();
        m.identity = true;
        m.codespaces.add(new long[]{2, 0, 0xFFFF});
        return m;
    }

    boolean hasUnicode() {
        return !bfChars.isEmpty() || !bfRanges.isEmpty();
    }

    private static long key(int len, long code) {
        return ((long) len << 40) | code;
    }

    static PdfCMap parse(byte[] data) {
        PdfCMap m = new PdfCMap();
        PdfParser p = PdfParser.of(data);
        while (true) {
            Object o = p.nextToken();
            if (o == PdfParser.EOF) break;
            if (!(o instanceof PdfParser.Op)) continue;
            String n = ((PdfParser.Op) o).name;
            if (n.equals("begincodespacerange")) {
                List<Object> items = section(p, "endcodespacerange");
                for (int i = 0; i + 1 < items.size(); i += 2) {
                    if (items.get(i) instanceof PdfString && items.get(i + 1) instanceof PdfString) {
                        byte[] lo = ((PdfString) items.get(i)).bytes, hi = ((PdfString) items.get(i + 1)).bytes;
                        m.codespaces.add(new long[]{lo.length, value(lo), value(hi)});
                    }
                }
            } else if (n.equals("beginbfchar")) {
                List<Object> items = section(p, "endbfchar");
                for (int i = 0; i + 1 < items.size(); i += 2) {
                    if (!(items.get(i) instanceof PdfString)) continue;
                    byte[] src = ((PdfString) items.get(i)).bytes;
                    String dst = dest(items.get(i + 1));
                    if (dst != null) m.bfChars.put(key(src.length, value(src)), dst);
                }
            } else if (n.equals("beginbfrange")) {
                List<Object> items = section(p, "endbfrange");
                for (int i = 0; i + 2 < items.size(); i += 3) {
                    if (!(items.get(i) instanceof PdfString) || !(items.get(i + 1) instanceof PdfString)) continue;
                    byte[] lo = ((PdfString) items.get(i)).bytes, hi = ((PdfString) items.get(i + 1)).bytes;
                    Object d = items.get(i + 2);
                    Range r;
                    if (d instanceof List) {
                        List<String> l = new ArrayList<String>();
                        for (Object x : (List<?>) d) {
                            String s = dest(x);
                            l.add(s == null ? "" : s);
                        }
                        r = new Range(value(lo), value(hi), null, l, 0);
                    } else {
                        String s = dest(d);
                        if (s == null) continue;
                        r = new Range(value(lo), value(hi), s, null, 0);
                    }
                    TreeMap<Long, Range> t = m.bfRanges.get(lo.length);
                    if (t == null) {
                        t = new TreeMap<Long, Range>();
                        m.bfRanges.put(lo.length, t);
                    }
                    t.put(r.lo, r);
                }
            } else if (n.equals("begincidchar")) {
                List<Object> items = section(p, "endcidchar");
                for (int i = 0; i + 1 < items.size(); i += 2) {
                    if (items.get(i) instanceof PdfString && items.get(i + 1) instanceof Number) {
                        byte[] src = ((PdfString) items.get(i)).bytes;
                        m.cidChars.put(key(src.length, value(src)), ((Number) items.get(i + 1)).intValue());
                    }
                }
            } else if (n.equals("begincidrange")) {
                List<Object> items = section(p, "endcidrange");
                for (int i = 0; i + 2 < items.size(); i += 3) {
                    if (items.get(i) instanceof PdfString && items.get(i + 1) instanceof PdfString && items.get(i + 2) instanceof Number) {
                        byte[] lo = ((PdfString) items.get(i)).bytes, hi = ((PdfString) items.get(i + 1)).bytes;
                        Range r = new Range(value(lo), value(hi), null, null, ((Number) items.get(i + 2)).intValue());
                        TreeMap<Long, Range> t = m.cidRanges.get(lo.length);
                        if (t == null) {
                            t = new TreeMap<Long, Range>();
                            m.cidRanges.put(lo.length, t);
                        }
                        t.put(r.lo, r);
                    }
                }
            }
        }
        return m;
    }

    private static List<Object> section(PdfParser p, String end) {
        List<Object> items = new ArrayList<Object>();
        while (true) {
            Object o = p.nextToken();
            if (o == PdfParser.EOF) break;
            if (o instanceof PdfParser.Op) {
                if (((PdfParser.Op) o).name.equals(end)) break;
                continue;
            }
            items.add(o);
        }
        return items;
    }

    private static long value(byte[] b) {
        long v = 0;
        for (byte x : b) v = (v << 8) | (x & 0xFF);
        return v;
    }

    private static String dest(Object o) {
        try {
            if (o instanceof PdfString) {
                byte[] b = ((PdfString) o).bytes;
                if (b.length == 1) return String.valueOf((char) (b[0] & 0xFF));
                return new String(b, "UTF-16BE");
            }
            if (o instanceof PdfName) return GlyphList.unicode(((PdfName) o).value);
        } catch (UnsupportedEncodingException e) {
            return null;
        }
        return null;
    }

    /** How many bytes the next code of the string has. defaultLen is used when the map has no code space. */
    int codeLength(byte[] s, int pos, int defaultLen) {
        if (codespaces.isEmpty()) return Math.min(defaultLen, s.length - pos);
        int maxLen = 0;
        for (int len = 1; len <= 4 && pos + len <= s.length; len++) {
            long code = 0;
            for (int i = 0; i < len; i++) code = (code << 8) | (s[pos + i] & 0xFF);
            for (long[] cs : codespaces) {
                if (cs[0] != len) continue;
                boolean ok = true;
                for (int i = 0; i < len; i++) {
                    int shift = 8 * (len - 1 - i);
                    long b = (code >> shift) & 0xFF, lo = (cs[1] >> shift) & 0xFF, hi = (cs[2] >> shift) & 0xFF;
                    if (b < lo || b > hi) {
                        ok = false;
                        break;
                    }
                }
                if (ok) return len;
            }
        }
        for (long[] cs : codespaces) maxLen = Math.max(maxLen, (int) cs[0]);
        int minLen = 4;
        for (long[] cs : codespaces) minLen = Math.min(minLen, (int) cs[0]);
        return Math.max(1, Math.min(minLen, s.length - pos));
    }

    /** Unicode text of a code, or null. */
    String unicode(long code, int len) {
        String s = bfChars.get(key(len, code));
        if (s != null) return s;
        TreeMap<Long, Range> t = bfRanges.get(len);
        if (t == null) return null;
        Map.Entry<Long, Range> e = t.floorEntry(code);
        if (e == null || code > e.getValue().hi) return null;
        Range r = e.getValue();
        long off = code - r.lo;
        if (r.list != null) return off < r.list.size() ? r.list.get((int) off) : null;
        if (r.base.length() == 0) return null;
        if (off == 0) return r.base;
        char last = r.base.charAt(r.base.length() - 1);
        return r.base.substring(0, r.base.length() - 1) + (char) (last + off);
    }

    /** Glyph number (CID) of a code. -1 when the map does not say. */
    int cid(long code, int len) {
        if (identity) return (int) code;
        Integer c = cidChars.get(key(len, code));
        if (c != null) return c;
        TreeMap<Long, Range> t = cidRanges.get(len);
        if (t == null) return -1;
        Map.Entry<Long, Range> e = t.floorEntry(code);
        if (e == null || code > e.getValue().hi) return -1;
        return e.getValue().cid + (int) (code - e.getValue().lo);
    }
}
