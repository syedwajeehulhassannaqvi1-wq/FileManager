package com.wajeeh.fmpdf;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** A font of a PDF page, only as far as needed to read the text: which Unicode text a code is, and how wide it is. */
final class PdfFont {

    interface Sink {
        /** width1000: width in thousandths of the font size. */
        void glyph(String text, double width1000, boolean isSpace);
    }

    // widths of Helvetica (codes 32 to 126), used when a standard font has no /Widths
    private static final int[] HELV = {278, 278, 355, 556, 556, 889, 667, 191, 333, 333, 389, 584, 278, 333, 278, 278,
            556, 556, 556, 556, 556, 556, 556, 556, 556, 556, 278, 278, 584, 584, 584, 556, 1015,
            667, 667, 722, 722, 667, 611, 778, 722, 278, 500, 667, 556, 833, 722, 778, 667, 778, 722, 667, 611, 722, 667, 944, 667,
            667, 611, 278, 278, 278, 469, 556, 333,
            556, 556, 500, 556, 556, 278, 556, 556, 222, 222, 500, 222, 833, 556, 556, 556, 556, 333, 500, 278, 556, 500, 722, 500,
            500, 500, 334, 260, 334, 584};

    private boolean composite = false;
    private boolean type3 = false;
    private boolean courier = false;
    private PdfCMap toUnicode;
    private PdfCMap encoding;                 // composite fonts
    private String[] table = new String[256]; // simple fonts: text of every code
    private double[] widths = new double[256];
    private boolean hasWidths = false;
    private double missingWidth = 0;
    private double defaultWidth = 1000;       // composite fonts: /DW
    private final Map<Integer, Double> cidWidths = new HashMap<Integer, Double>();
    private double fontMatrixScale = 1;       // Type 3

    static PdfFont load(PdfDocument doc, PdfDict fd) {
        PdfFont f = new PdfFont();
        try {
            f.init(doc, fd);
        } catch (RuntimeException e) {
            // a damaged font still gives something: codes as Latin-1
            if (f.table[65] == null) f.table = GlyphList.latin1();
        }
        return f;
    }

    private void init(PdfDocument doc, PdfDict fd) {
        String subtype = doc.nameValue(fd.get("Subtype"), "Type1");
        String baseFont = doc.nameValue(fd.get("BaseFont"), "");
        courier = baseFont.toLowerCase().contains("courier");
        PdfStream tu = doc.asStream(fd.get("ToUnicode"));
        if (tu != null) {
            try {
                toUnicode = PdfCMap.parse(doc.decodedBytes(tu));
            } catch (PdfException e) {
                toUnicode = null;
            }
        }
        if (subtype.equals("Type0")) {
            composite = true;
            initComposite(doc, fd);
            return;
        }
        type3 = subtype.equals("Type3");
        if (type3) {
            List<Object> fm = doc.asArray(fd.get("FontMatrix"));
            if (fm != null && !fm.isEmpty()) fontMatrixScale = Math.abs(doc.doubleValue(fm.get(0), 0.001));
            else fontMatrixScale = 0.001;
        }
        // text of every code: base encoding, then the differences
        String[] base;
        Object enc = doc.resolve(fd.get("Encoding"));
        PdfDict encDict = enc instanceof PdfDict ? (PdfDict) enc : null;
        String encName = enc instanceof PdfName ? ((PdfName) enc).value : (encDict != null ? doc.nameValue(encDict.get("BaseEncoding"), null) : null);
        if ("WinAnsiEncoding".equals(encName)) base = GlyphList.winAnsi();
        else if ("MacRomanEncoding".equals(encName)) base = GlyphList.macRoman();
        else if ("StandardEncoding".equals(encName)) base = GlyphList.standard();
        else if (subtype.equals("TrueType")) base = GlyphList.winAnsi();
        else if (baseFont.contains("Symbol") || baseFont.contains("Dingbats")) base = GlyphList.latin1();
        else base = GlyphList.standard();
        table = base.clone();
        if (encDict != null) {
            List<Object> diff = doc.asArray(encDict.get("Differences"));
            if (diff != null) {
                int code = 0;
                for (Object o : diff) {
                    Object r = doc.resolve(o);
                    if (r instanceof Number) {
                        code = ((Number) r).intValue();
                    } else if (r instanceof PdfName) {
                        if (code >= 0 && code < 256) table[code] = GlyphList.unicode(((PdfName) r).value);
                        code++;
                    }
                }
            }
        }
        // widths
        List<Object> w = doc.asArray(fd.get("Widths"));
        int first = doc.intValue(fd.get("FirstChar"), 0);
        PdfDict desc = doc.asDict(fd.get("FontDescriptor"));
        if (desc != null) missingWidth = doc.doubleValue(desc.get("MissingWidth"), 0);
        if (w != null) {
            hasWidths = true;
            for (int i = 0; i < w.size(); i++) {
                int c = first + i;
                if (c >= 0 && c < 256) widths[c] = doc.doubleValue(w.get(i), missingWidth);
            }
            for (int c = 0; c < 256; c++) {
                if (c < first || c >= first + w.size()) widths[c] = missingWidth;
            }
        }
    }

    private void initComposite(PdfDocument doc, PdfDict fd) {
        Object enc = doc.resolve(fd.get("Encoding"));
        if (enc instanceof PdfName) {
            encoding = PdfCMap.identity();   // Identity-H / Identity-V, and predefined maps are treated as two byte codes
        } else if (enc instanceof PdfStream) {
            try {
                encoding = PdfCMap.parse(doc.decodedBytes((PdfStream) enc));
            } catch (PdfException e) {
                encoding = PdfCMap.identity();
            }
        } else {
            encoding = PdfCMap.identity();
        }
        List<Object> desc = doc.asArray(fd.get("DescendantFonts"));
        PdfDict cid = desc != null && !desc.isEmpty() ? doc.asDict(desc.get(0)) : null;
        if (cid == null) return;
        defaultWidth = doc.doubleValue(cid.get("DW"), 1000);
        List<Object> w = doc.asArray(cid.get("W"));
        if (w != null) {
            int i = 0;
            while (i < w.size()) {
                Object a = doc.resolve(w.get(i));
                if (!(a instanceof Number) || i + 1 >= w.size()) break;
                int c1 = ((Number) a).intValue();
                Object b = doc.resolve(w.get(i + 1));
                if (b instanceof List) {
                    List<?> l = (List<?>) b;
                    for (int k = 0; k < l.size(); k++) cidWidths.put(c1 + k, doc.doubleValue(l.get(k), defaultWidth));
                    i += 2;
                } else if (b instanceof Number && i + 2 < w.size()) {
                    int c2 = ((Number) b).intValue();
                    double wd = doc.doubleValue(w.get(i + 2), defaultWidth);
                    if (c2 - c1 < 70000) for (int c = c1; c <= c2; c++) cidWidths.put(c, wd);
                    i += 3;
                } else {
                    break;
                }
            }
        }
    }

    private double simpleWidth(int code) {
        if (hasWidths) return type3 ? widths[code] * fontMatrixScale * 1000 : widths[code];
        if (courier) return 600;
        if (code >= 32 && code <= 126) return HELV[code - 32];
        return 500;
    }

    /** Splits the string of a Tj / TJ operator into letters. */
    void decode(byte[] s, Sink sink) {
        if (composite) {
            int pos = 0;
            while (pos < s.length) {
                int len = Math.max(1, encoding.codeLength(s, pos, 2));
                if (pos + len > s.length) len = s.length - pos;
                long code = 0;
                for (int i = 0; i < len; i++) code = (code << 8) | (s[pos + i] & 0xFF);
                pos += len;
                String text = toUnicode != null ? toUnicode.unicode(code, len) : null;
                if (text == null && toUnicode != null && len == 2) text = toUnicode.unicode(code, 1);
                if (text == null && toUnicode == null) text = "";
                if (text == null) text = "";
                int cid = encoding.cid(code, len);
                if (cid < 0) cid = (int) code;
                Double w = cidWidths.get(cid);
                sink.glyph(text, w != null ? w : defaultWidth, len == 1 && code == 32);
            }
            return;
        }
        for (byte x : s) {
            int code = x & 0xFF;
            String text = null;
            if (toUnicode != null) text = toUnicode.unicode(code, 1);
            if (text == null) text = table[code];
            if (text == null) text = code >= 32 ? String.valueOf((char) code) : "";
            sink.glyph(text, simpleWidth(code), code == 32);
        }
    }
}
