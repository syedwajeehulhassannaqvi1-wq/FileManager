package com.wajeeh.fmpdf;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Writes a copy of a PDF without the password protection: every object is read (and decrypted), and written again
 * in a plain file with a new cross reference table. Pictures, fonts and pages are copied as they are.
 */
final class PdfWriter {

    private PdfWriter() {
    }

    private static final class Counter extends OutputStream {
        final OutputStream out;
        long count = 0;

        Counter(OutputStream out) {
            this.out = out;
        }

        @Override public void write(int b) throws IOException {
            out.write(b);
            count++;
        }

        @Override public void write(byte[] b, int off, int len) throws IOException {
            out.write(b, off, len);
            count += len;
        }

        @Override public void flush() throws IOException {
            out.flush();
        }
    }

    static void saveCopy(PdfDocument doc, File file) throws IOException {
        boolean ok = false;
        FileOutputStream fo = new FileOutputStream(file);
        try {
            Counter out = new Counter(new BufferedOutputStream(fo, 1 << 16));
            writeAscii(out, "%PDF-1.7\n%\u00E2\u00E3\u00CF\u00D3\n");
            List<Integer> nums = doc.objectNumbers();
            int max = 0;
            for (int n : nums) max = Math.max(max, n);
            long[] offsets = new long[max + 1];
            boolean[] written = new boolean[max + 1];
            for (int num : nums) {
                if (num == doc.encryptObjectNumber()) continue;
                Object o = doc.objectForCopy(num);
                if (o == null) continue;
                if (o instanceof PdfStream) {
                    Object type = ((PdfStream) o).dict.get("Type");
                    if (type instanceof PdfName) {
                        String t = ((PdfName) type).value;
                        if (t.equals("XRef") || t.equals("ObjStm")) continue;
                    }
                }
                offsets[num] = out.count;
                written[num] = true;
                writeAscii(out, num + " 0 obj\n");
                if (o instanceof PdfStream) writeStream(out, doc, (PdfStream) o);
                else writeValue(out, o);
                writeAscii(out, "\nendobj\n");
            }
            long xrefAt = out.count;
            writeAscii(out, "xref\n0 " + (max + 1) + "\n");
            writeAscii(out, "0000000000 65535 f \n");
            for (int i = 1; i <= max; i++) {
                if (written[i]) writeAscii(out, String.format(Locale.US, "%010d 00000 n \n", offsets[i]));
                else writeAscii(out, "0000000000 00000 f \n");
            }
            PdfDict tr = new PdfDict();
            tr.put("Size", Long.valueOf(max + 1));
            PdfDict old = doc.trailer();
            for (String k : new String[]{"Root", "Info", "ID"}) {
                if (old.get(k) != null) tr.put(k, old.get(k));
            }
            writeAscii(out, "trailer\n");
            writeValue(out, tr);
            writeAscii(out, "\nstartxref\n" + xrefAt + "\n%%EOF\n");
            out.flush();
            ok = true;
        } finally {
            fo.close();
            if (!ok) file.delete();
        }
    }

    private static void writeStream(OutputStream out, PdfDocument doc, PdfStream s) throws IOException {
        byte[] data = doc.decryptedRawBytes(s);
        PdfDict d = new PdfDict();
        d.putAll(s.dict);
        removeCryptFilter(d);
        d.put("Length", Long.valueOf(data.length));
        writeValue(out, d);
        writeAscii(out, "\nstream\n");
        out.write(data, 0, data.length);
        writeAscii(out, "\nendstream");
    }

    /** The "Crypt" filter only says that a stream is not encrypted. After decryption it is not needed. */
    private static void removeCryptFilter(PdfDict d) {
        Object f = d.get("Filter");
        if (f instanceof PdfName && ((PdfName) f).value.equals("Crypt")) {
            d.remove("Filter");
            d.remove("DecodeParms");
        } else if (f instanceof List) {
            List<?> l = (List<?>) f;
            for (int i = 0; i < l.size(); i++) {
                if (l.get(i) instanceof PdfName && ((PdfName) l.get(i)).value.equals("Crypt")) {
                    List<Object> nf = new ArrayList<Object>(l);
                    nf.remove(i);
                    if (nf.isEmpty()) d.remove("Filter");
                    else d.put("Filter", nf);
                    Object dp = d.get("DecodeParms");
                    if (dp instanceof List && i < ((List<?>) dp).size()) {
                        List<Object> nd = new ArrayList<Object>((List<?>) dp);
                        nd.remove(i);
                        if (nd.isEmpty()) d.remove("DecodeParms");
                        else d.put("DecodeParms", nd);
                    }
                    break;
                }
            }
        }
    }

    private static void writeAscii(OutputStream out, String s) throws IOException {
        byte[] b = new byte[s.length()];
        for (int i = 0; i < b.length; i++) b[i] = (byte) s.charAt(i);
        out.write(b, 0, b.length);
    }

    static void writeValue(OutputStream out, Object v) throws IOException {
        if (v == null || v == PdfParser.NULL) {
            writeAscii(out, "null");
        } else if (v instanceof Boolean) {
            writeAscii(out, ((Boolean) v) ? "true" : "false");
        } else if (v instanceof Double || v instanceof Float) {
            double d = ((Number) v).doubleValue();
            String s = String.format(Locale.US, "%.6f", d);
            if (s.indexOf('.') >= 0) {
                int e = s.length();
                while (e > 0 && s.charAt(e - 1) == '0') e--;
                if (e > 0 && s.charAt(e - 1) == '.') e--;
                s = s.substring(0, e);
            }
            writeAscii(out, s.length() == 0 || s.equals("-") ? "0" : s);
        } else if (v instanceof Number) {
            writeAscii(out, String.valueOf(((Number) v).longValue()));
        } else if (v instanceof PdfName) {
            StringBuilder sb = new StringBuilder("/");
            String n = ((PdfName) v).value;
            for (int i = 0; i < n.length(); i++) {
                char c = n.charAt(i);
                if (c <= 32 || c >= 127 || PdfParser.isDelim(c) || c == '#') sb.append('#').append(String.format("%02X", (int) c & 0xFF));
                else sb.append(c);
            }
            writeAscii(out, sb.toString());
        } else if (v instanceof PdfString) {
            byte[] b = ((PdfString) v).bytes;
            StringBuilder sb = new StringBuilder(b.length * 2 + 2).append('<');
            for (byte x : b) sb.append(String.format("%02X", x & 0xFF));
            writeAscii(out, sb.append('>').toString());
        } else if (v instanceof PdfRef) {
            writeAscii(out, ((PdfRef) v).num + " " + ((PdfRef) v).gen + " R");
        } else if (v instanceof List) {
            writeAscii(out, "[");
            boolean first = true;
            for (Object o : (List<?>) v) {
                if (!first) writeAscii(out, " ");
                first = false;
                writeValue(out, o);
            }
            writeAscii(out, "]");
        } else if (v instanceof PdfDict) {
            writeAscii(out, "<<");
            for (Map.Entry<String, Object> e : ((PdfDict) v).entrySet()) {
                writeValue(out, new PdfName(e.getKey()));
                writeAscii(out, " ");
                writeValue(out, e.getValue());
                writeAscii(out, "\n");
            }
            writeAscii(out, ">>");
        } else {
            writeAscii(out, "null");
        }
    }
}
