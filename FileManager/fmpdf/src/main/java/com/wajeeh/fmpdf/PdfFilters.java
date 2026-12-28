package com.wajeeh.fmpdf;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/** Undoes the compression of stream data: Flate, LZW, ASCII85, ASCIIHex, RunLength, with the PNG and TIFF predictors. */
final class PdfFilters {

    private PdfFilters() {
    }

    /** True for filters that make pictures (the library cannot read them and does not need to). */
    static boolean isImageFilter(String n) {
        return n.equals("DCTDecode") || n.equals("DCT") || n.equals("JPXDecode") || n.equals("CCITTFaxDecode")
                || n.equals("CCF") || n.equals("JBIG2Decode");
    }

    static byte[] decode(byte[] data, PdfDocument doc, PdfDict dict, boolean inlineImage) throws PdfException {
        Object f = doc.resolve(dict.get("Filter"));
        if (f == null && inlineImage) f = doc.resolve(dict.get("F"));
        Object p = doc.resolve(dict.get("DecodeParms"));
        if (p == null) p = doc.resolve(dict.get("DP"));
        List<String> names = new ArrayList<String>();
        if (f instanceof PdfName) {
            names.add(((PdfName) f).value);
        } else if (f instanceof List) {
            for (Object o : (List<?>) f) {
                Object r = doc.resolve(o);
                if (r instanceof PdfName) names.add(((PdfName) r).value);
            }
        }
        byte[] cur = data;
        for (int i = 0; i < names.size(); i++) {
            PdfDict parms = null;
            if (p instanceof PdfDict && names.size() == 1) {
                parms = (PdfDict) p;
            } else if (p instanceof List && i < ((List<?>) p).size()) {
                Object o = doc.resolve(((List<?>) p).get(i));
                if (o instanceof PdfDict) parms = (PdfDict) o;
            } else if (p instanceof PdfDict) {
                parms = (PdfDict) p;
            }
            String n = names.get(i);
            if (n.equals("FlateDecode") || n.equals("Fl")) {
                cur = applyPredictor(flate(cur), parms, doc);
            } else if (n.equals("LZWDecode") || n.equals("LZW")) {
                int early = parms != null ? doc.intValue(parms.get("EarlyChange"), 1) : 1;
                cur = applyPredictor(lzw(cur, early), parms, doc);
            } else if (n.equals("ASCII85Decode") || n.equals("A85")) {
                cur = ascii85(cur);
            } else if (n.equals("ASCIIHexDecode") || n.equals("AHx")) {
                cur = asciiHex(cur);
            } else if (n.equals("RunLengthDecode") || n.equals("RL")) {
                cur = runLength(cur);
            } else if (n.equals("Crypt")) {
                // decryption was done when the bytes were read
                continue;
            } else {
                throw new PdfException("Unsupported stream filter " + n);
            }
        }
        return cur;
    }

    // ------------------------------------------------------------------ Flate

    static byte[] flate(byte[] in) {
        byte[] r = inflate(in, 0, false);
        if (r != null && (r.length > 0 || in.length <= 2)) return r;
        // some files have a damaged header: try the data without the two header bytes
        if (in.length > 2) {
            byte[] r2 = inflate(in, 2, true);
            if (r2 != null && r2.length > 0) return r2;
        }
        return r != null ? r : new byte[0];
    }

    private static byte[] inflate(byte[] in, int off, boolean raw) {
        Inflater inf = new Inflater(raw);
        try {
            inf.setInput(in, off, in.length - off);
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(64, in.length * 3));
            byte[] buf = new byte[16384];
            while (!inf.finished()) {
                int n;
                try {
                    n = inf.inflate(buf);
                } catch (DataFormatException e) {
                    break;   // keep what could be read (damaged or cut file)
                }
                if (n == 0) {
                    if (inf.needsInput() || inf.needsDictionary()) break;
                } else {
                    out.write(buf, 0, n);
                }
            }
            return out.toByteArray();
        } finally {
            inf.end();
        }
    }

    // ------------------------------------------------------------------ predictors

    private static byte[] applyPredictor(byte[] d, PdfDict parms, PdfDocument doc) {
        if (parms == null) return d;
        int pred = doc.intValue(parms.get("Predictor"), 1);
        if (pred <= 1) return d;
        int colors = Math.max(1, doc.intValue(parms.get("Colors"), 1));
        int bpc = doc.intValue(parms.get("BitsPerComponent"), 8);
        int columns = Math.max(1, doc.intValue(parms.get("Columns"), 1));
        int rowBytes = (colors * bpc * columns + 7) / 8;
        int bpp = Math.max(1, (colors * bpc + 7) / 8);
        if (pred == 2) {
            if (bpc != 8) return d;
            byte[] out = d.clone();
            for (int row = 0; row + rowBytes <= out.length; row += rowBytes) {
                for (int i = bpp; i < rowBytes; i++) out[row + i] = (byte) (out[row + i] + out[row + i - bpp]);
            }
            return out;
        }
        int rows = d.length / (rowBytes + 1);
        int extra = d.length % (rowBytes + 1);
        if (extra > 1) rows++;   // a last row that is cut short
        byte[] out = new byte[rows * rowBytes];
        byte[] prev = new byte[rowBytes];
        byte[] cur = new byte[rowBytes];
        int ip = 0;
        for (int r = 0; r < rows; r++) {
            if (ip >= d.length) break;
            int ft = d[ip++] & 0xFF;
            int n = Math.min(rowBytes, d.length - ip);
            java.util.Arrays.fill(cur, (byte) 0);
            System.arraycopy(d, ip, cur, 0, n);
            ip += n;
            switch (ft) {
                case 1:
                    for (int i = bpp; i < rowBytes; i++) cur[i] = (byte) (cur[i] + cur[i - bpp]);
                    break;
                case 2:
                    for (int i = 0; i < rowBytes; i++) cur[i] = (byte) (cur[i] + prev[i]);
                    break;
                case 3:
                    for (int i = 0; i < rowBytes; i++) {
                        int left = i >= bpp ? cur[i - bpp] & 0xFF : 0;
                        cur[i] = (byte) (cur[i] + ((left + (prev[i] & 0xFF)) >> 1));
                    }
                    break;
                case 4:
                    for (int i = 0; i < rowBytes; i++) {
                        int a = i >= bpp ? cur[i - bpp] & 0xFF : 0;
                        int b = prev[i] & 0xFF;
                        int c = i >= bpp ? prev[i - bpp] & 0xFF : 0;
                        int pp = a + b - c;
                        int pa = Math.abs(pp - a), pb = Math.abs(pp - b), pc = Math.abs(pp - c);
                        int pr = (pa <= pb && pa <= pc) ? a : (pb <= pc ? b : c);
                        cur[i] = (byte) (cur[i] + pr);
                    }
                    break;
                default:
                    break;
            }
            System.arraycopy(cur, 0, out, r * rowBytes, rowBytes);
            byte[] t = prev;
            prev = cur;
            cur = t;
        }
        return out;
    }

    // ------------------------------------------------------------------ LZW

    static byte[] lzw(byte[] in, int earlyChange) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(in.length * 3);
        byte[][] table = new byte[4096][];
        for (int i = 0; i < 256; i++) table[i] = new byte[]{(byte) i};
        int next = 258;
        int bits = 9;
        long acc = 0;
        int nacc = 0;
        int ip = 0;
        byte[] prev = null;
        while (true) {
            while (nacc < bits && ip < in.length) {
                acc = (acc << 8) | (in[ip++] & 0xFF);
                nacc += 8;
            }
            if (nacc < bits) break;
            int code = (int) ((acc >> (nacc - bits)) & ((1 << bits) - 1));
            nacc -= bits;
            if (code == 256) {
                next = 258;
                bits = 9;
                prev = null;
                continue;
            }
            if (code == 257) break;
            byte[] entry;
            if (code < next && table[code] != null) {
                entry = table[code];
            } else if (prev != null) {
                entry = new byte[prev.length + 1];
                System.arraycopy(prev, 0, entry, 0, prev.length);
                entry[prev.length] = prev[0];
            } else {
                break;
            }
            out.write(entry, 0, entry.length);
            if (prev != null && next < 4096) {
                byte[] ne = new byte[prev.length + 1];
                System.arraycopy(prev, 0, ne, 0, prev.length);
                ne[prev.length] = entry[0];
                table[next++] = ne;
            }
            prev = entry;
            int limit = next + earlyChange;
            if (limit >= 2048) bits = 12;
            else if (limit >= 1024) bits = 11;
            else if (limit >= 512) bits = 10;
            else bits = 9;
        }
        return out.toByteArray();
    }

    // ------------------------------------------------------------------ ASCII filters, RunLength

    static byte[] ascii85(byte[] in) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(in.length);
        int i = 0;
        if (in.length >= 2 && in[0] == '<' && in[1] == '~') i = 2;
        long group = 0;
        int count = 0;
        for (; i < in.length; i++) {
            int c = in[i] & 0xFF;
            if (c == '~') break;
            if (PdfParser.isWs(c)) continue;
            if (c == 'z' && count == 0) {
                out.write(0);
                out.write(0);
                out.write(0);
                out.write(0);
                continue;
            }
            if (c < '!' || c > 'u') continue;
            group = group * 85 + (c - '!');
            count++;
            if (count == 5) {
                out.write((int) (group >> 24) & 0xFF);
                out.write((int) (group >> 16) & 0xFF);
                out.write((int) (group >> 8) & 0xFF);
                out.write((int) group & 0xFF);
                group = 0;
                count = 0;
            }
        }
        if (count > 1) {
            for (int k = count; k < 5; k++) group = group * 85 + 84;
            for (int k = 0; k < count - 1; k++) out.write((int) (group >> (24 - 8 * k)) & 0xFF);
        }
        return out.toByteArray();
    }

    static byte[] asciiHex(byte[] in) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(in.length / 2);
        int hi = -1;
        for (byte x : in) {
            int c = x & 0xFF;
            if (c == '>') break;
            int h = PdfParser.hex(c);
            if (h < 0) continue;
            if (hi < 0) {
                hi = h;
            } else {
                out.write(hi * 16 + h);
                hi = -1;
            }
        }
        if (hi >= 0) out.write(hi * 16);
        return out.toByteArray();
    }

    static byte[] runLength(byte[] in) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(in.length * 2);
        int i = 0;
        while (i < in.length) {
            int n = in[i++] & 0xFF;
            if (n == 128) break;
            if (n < 128) {
                int cnt = Math.min(n + 1, in.length - i);
                out.write(in, i, cnt);
                i += cnt;
            } else if (i < in.length) {
                int v = in[i++];
                for (int k = 0; k < 257 - n; k++) out.write(v);
            }
        }
        return out.toByteArray();
    }
}
