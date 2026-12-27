package com.wajeeh.fmpdf;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.Deflater;

/** Tests of the PDF library with real PDF files (made by reportlab, qpdf and pypdf, see make_fixtures.py). */
public class PdfTests {

    static int checks = 0, failures = 0;
    static File data = new File("tests/data");
    static File outDir = new File("/tmp/fmpdf_out");

    static void check(boolean ok, String what) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("  FAIL: " + what);
        }
    }

    static byte[] readFile(File f) throws IOException {
        FileInputStream in = new FileInputStream(f);
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[65536];
            int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            return bo.toByteArray();
        } finally {
            in.close();
        }
    }

    static String norm(String s) {
        return s.replaceAll("\\s+", " ").trim();
    }

    static String[] expectedPages(String name) throws IOException {
        String all = new String(readFile(new File(data, name + ".expected")), "UTF-8");
        String[] pages = all.split("\n=====PAGE=====\n", -1);
        for (int i = 0; i < pages.length; i++) pages[i] = norm(pages[i]);
        return pages;
    }

    /** Opens the file and compares the text of all pages with the .expected file. */
    static boolean sameText(String file, String expectedName, String password) {
        try {
            String[] exp = expectedPages(expectedName);
            PdfReader r = PdfReader.open(new File(data, file + ".pdf"), password);
            try {
                if (r.pageCount() != exp.length) {
                    System.out.println("    " + file + ": pages " + r.pageCount() + " expected " + exp.length);
                    return false;
                }
                for (int i = 0; i < exp.length; i++) {
                    String got = norm(r.pageText(i));
                    if (!got.equals(exp[i])) {
                        System.out.println("    " + file + " page " + (i + 1) + ": got [" + got + "] expected [" + exp[i] + "]");
                        return false;
                    }
                }
                return true;
            } finally {
                r.close();
            }
        } catch (IOException e) {
            System.out.println("    " + file + ": " + e);
            return false;
        }
    }

    public static void main(String[] args) throws Exception {
        outDir.mkdirs();
        parserTests();
        filterTests();
        cmapTests();
        textTests();
        structureTests();
        encryptionTests();
        copyTests();
        System.out.println("PDF tests: " + checks + " checks, " + failures + " failures");
        if (failures > 0) System.exit(1);
    }

    // ------------------------------------------------------------------ parser

    static Object parse(String s) {
        try {
            return new PdfParser(java.nio.ByteBuffer.wrap(s.getBytes("ISO-8859-1")), 0).nextObject();
        } catch (java.io.UnsupportedEncodingException e) {
            throw new RuntimeException(e);
        }
    }

    static void parserTests() throws Exception {
        check(parse("12").equals(Long.valueOf(12)) && parse("-7").equals(Long.valueOf(-7)) && parse("+3").equals(Long.valueOf(3)), "integers");
        check(parse("3.5").equals(Double.valueOf(3.5)) && parse(".25").equals(Double.valueOf(0.25)) && parse("-.5").equals(Double.valueOf(-0.5)), "reals");
        check(parse("5.").equals(Double.valueOf(5.0)) && parse("--5").equals(Long.valueOf(-5)), "odd numbers");
        check(parse("true") == Boolean.TRUE && parse("null") == PdfParser.NULL, "keywords");
        check(parse("/Name#20With#23Hash") instanceof PdfName && ((PdfName) parse("/Name#20With#23Hash")).value.equals("Name With#Hash"), "name with #xx");
        PdfString s1 = (PdfString) parse("(a\\(b\\)c\\\\ \\101\\n(nested) end)");
        check(new String(s1.bytes, "ISO-8859-1").equals("a(b)c\\ A\n(nested) end"), "literal string escapes and nesting");
        PdfString s2 = (PdfString) parse("(line\\\ncontinued)");
        check(new String(s2.bytes, "ISO-8859-1").equals("linecontinued"), "string line continuation");
        PdfString h = (PdfString) parse("<48 65 6C6C 6F7>");
        check(new String(h.bytes, "ISO-8859-1").equals("Hellop"), "hex string with spaces and odd length");
        Object ref = parse("12 0 R");
        check(ref instanceof PdfRef && ((PdfRef) ref).num == 12, "reference");
        Object arr = parse("[1 2 R 3 (x) /N [4 5] << /K 1 >>]");
        List<?> l = (List<?>) arr;
        check(l.size() == 6 && l.get(0) instanceof PdfRef && l.get(5) instanceof PdfDict && l.get(4) instanceof List, "array with a reference and nested values");
        PdfDict d = (PdfDict) parse("<< /Type /Page /Kids [1 0 R 2 0 R] /Count 2 /Sub << /A (b) >> /Flag true % comment\n /Len 5 0 R >>");
        check(d.size() == 6 && ((List<?>) d.get("Kids")).size() == 2 && d.get("Len") instanceof PdfRef, "dictionary");
        check(((PdfDict) d.get("Sub")).get("A") instanceof PdfString, "nested dictionary");
        // content stream: no references, operators
        PdfParser p = PdfParser.of("BT /F1 12 Tf 1 0 0 1 10 20 Tm (Hi) Tj ET".getBytes("ISO-8859-1"));
        List<String> ops = new ArrayList<String>();
        Object o;
        while ((o = p.nextToken()) != PdfParser.EOF) if (o instanceof PdfParser.Op) ops.add(((PdfParser.Op) o).name);
        check(ops.toString().equals("[BT, Tf, Tm, Tj, ET]"), "content stream operators " + ops);
        PdfParser q = PdfParser.of("1 0 0 1 5 6 cm".getBytes("ISO-8859-1"));
        int count = 0;
        while ((o = q.nextToken()) != PdfParser.EOF) if (o instanceof Long) count++;
        check(count == 6, "numbers in a content stream stay numbers (no reference)");
        check(parse("") == PdfParser.EOF && parse("   % only a comment") == PdfParser.EOF, "empty input");
        // damaged input must not loop or crash
        for (String bad : new String[]{"<<", "[", "(", "<4", "<< /A", "<< /A [", ">>", "]", ")", "/", "<</A<</B"}) {
            try {
                Object r = parse(bad);
                check(true, "damaged input " + bad + " gives " + r);
            } catch (RuntimeException e) {
                check(false, "damaged input " + bad + " threw " + e);
            }
        }
    }

    // ------------------------------------------------------------------ filters

    static void filterTests() throws Exception {
        // the example of the PDF specification for LZW
        byte[] lzwIn = {(byte) 0x80, 0x0B, 0x60, 0x50, 0x22, 0x0C, 0x0C, (byte) 0x85, 0x01};
        byte[] lzwOut = PdfFilters.lzw(lzwIn, 1);
        byte[] want = {45, 45, 45, 45, 45, 65, 45, 45, 45, 66};
        check(java.util.Arrays.equals(lzwOut, want), "LZW example of the specification");
        check(new String(PdfFilters.asciiHex("48656C6C6F>".getBytes("ISO-8859-1")), "ISO-8859-1").equals("Hello"), "ASCIIHex");
        check(new String(PdfFilters.asciiHex("48 65 6c 6C 6F 7>".getBytes("ISO-8859-1")), "ISO-8859-1").equals("Hellop"), "ASCIIHex odd");
        check(new String(PdfFilters.ascii85("87cURD]i,\"Ebo80~>".getBytes("ISO-8859-1")), "ISO-8859-1").equals("Hello World!"), "ASCII85 " +
                new String(PdfFilters.ascii85("87cURD]i,\"Ebo80~>".getBytes("ISO-8859-1")), "ISO-8859-1"));
        check(PdfFilters.ascii85("<~z~>".getBytes("ISO-8859-1")).length == 4, "ASCII85 z and <~ ~>");
        byte[] rl = {2, 'a', 'b', 'c', (byte) 254, 'x', (byte) 128};
        check(new String(PdfFilters.runLength(rl), "ISO-8859-1").equals("abcxxx"), "RunLength");
        // Flate round trip, also cut and with a damaged header
        byte[] text = new byte[100000];
        for (int i = 0; i < text.length; i++) text[i] = (byte) ("lorem ipsum dolor sit amet ".charAt(i % 27));
        Deflater def = new Deflater();
        def.setInput(text);
        def.finish();
        byte[] buf = new byte[200000];
        int n = def.deflate(buf);
        byte[] z = java.util.Arrays.copyOf(buf, n);
        check(java.util.Arrays.equals(PdfFilters.flate(z), text), "Flate");
        byte[] cut = java.util.Arrays.copyOf(z, z.length / 2);
        byte[] part = PdfFilters.flate(cut);
        check(part.length > 1000 && part.length < text.length && java.util.Arrays.equals(part, java.util.Arrays.copyOf(text, part.length)),
                "Flate cut in the middle gives the first part (" + part.length + ")");
        check(PdfFilters.flate(new byte[]{1, 2, 3}).length == 0, "Flate garbage gives nothing");
        // PNG predictor "Up": every row adds the row above
        PdfDoc fake = new PdfDoc();
        PdfDict parms = new PdfDict();
        parms.put("Predictor", Long.valueOf(12));
        parms.put("Columns", Long.valueOf(4));
        byte[] pred = {2, 1, 2, 3, 4, 2, 1, 1, 1, 1};
        PdfDict dict = new PdfDict();
        dict.put("Filter", new PdfName("FlateDecode"));
        dict.put("DecodeParms", parms);
        Deflater d2 = new Deflater();
        d2.setInput(pred);
        d2.finish();
        byte[] b2 = new byte[100];
        int n2 = d2.deflate(b2);
        byte[] dec = PdfFilters.decode(java.util.Arrays.copyOf(b2, n2), fake.doc(), dict, false);
        check(java.util.Arrays.equals(dec, new byte[]{1, 2, 3, 4, 2, 3, 4, 5}), "PNG predictor Up " + java.util.Arrays.toString(dec));
        // unsupported picture filter reports an error
        PdfDict jp = new PdfDict();
        jp.put("Filter", new PdfName("DCTDecode"));
        try {
            PdfFilters.decode(new byte[]{1}, fake.doc(), jp, false);
            check(false, "DCT should be reported");
        } catch (PdfException e) {
            check(true, "DCT reported");
        }
    }

    /** A tiny PDF in memory, to have a PdfDocument for the helper methods. */
    static class PdfDoc {
        PdfDocument doc() throws IOException {
            String pdf = "%PDF-1.4\n1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n2 0 obj\n<< /Type /Pages /Kids [] /Count 0 >>\nendobj\n"
                    + "trailer\n<< /Root 1 0 R >>\n";
            return PdfDocument.open(pdf.getBytes("ISO-8859-1"), "");
        }
    }

    // ------------------------------------------------------------------ cmaps

    static void cmapTests() throws Exception {
        String cm = "/CIDInit /ProcSet findresource begin 12 dict begin begincmap\n"
                + "1 begincodespacerange <0000> <FFFF> endcodespacerange\n"
                + "2 beginbfchar <0003> <0020> <0005> <00660069> endbfchar\n"
                + "2 beginbfrange <0010> <0012> <0041> <0020> <0021> [<0061> <0062>] endbfrange\n"
                + "endcmap";
        PdfCMap m = PdfCMap.parse(cm.getBytes("ISO-8859-1"));
        check(" ".equals(m.unicode(3, 2)) && "fi".equals(m.unicode(5, 2)), "bfchar (also a ligature of two letters)");
        check("A".equals(m.unicode(0x10, 2)) && "C".equals(m.unicode(0x12, 2)), "bfrange with a start letter");
        check("a".equals(m.unicode(0x20, 2)) && "b".equals(m.unicode(0x21, 2)) && m.unicode(0x22, 2) == null, "bfrange with a list");
        check(m.unicode(0x99, 2) == null, "code that is not in the map");
        check(m.codeLength(new byte[]{0, 3, 0, 5}, 0, 1) == 2, "two byte codes from the code space");
        String mixed = "2 begincodespacerange <00> <7F> <8000> <FFFF> endcodespacerange 1 beginbfchar <41> <0058> endbfchar";
        PdfCMap m2 = PdfCMap.parse(mixed.getBytes("ISO-8859-1"));
        check(m2.codeLength(new byte[]{0x41, (byte) 0x80, 0x01}, 0, 1) == 1 && m2.codeLength(new byte[]{0x41, (byte) 0x80, 0x01}, 1, 1) == 2,
                "mixed one and two byte code space");
        check("X".equals(m2.unicode(0x41, 1)), "one byte bfchar");
        String cid = "1 begincodespacerange <0000> <FFFF> endcodespacerange 1 begincidrange <0100> <01FF> 500 endcidrange 1 begincidchar <0005> 77 endcidchar";
        PdfCMap m3 = PdfCMap.parse(cid.getBytes("ISO-8859-1"));
        check(m3.cid(0x105, 2) == 505 && m3.cid(5, 2) == 77 && m3.cid(0x300, 2) == -1, "cid range and char");
        check(PdfCMap.identity().cid(1234, 2) == 1234, "identity map");
        check(PdfCMap.parse(new byte[0]).unicode(1, 1) == null, "empty map");
    }

    // ------------------------------------------------------------------ text

    static void textTests() throws Exception {
        String[] same = {"plain", "plain_nocompress", "times_accents", "courier", "unicode_ttf", "form", "gaps", "image_only", "many_pages"};
        for (String f : same) check(sameText(f, f, ""), "text of " + f);
        // text cleaning
        check("fi fl".equals(PdfTextExtractor.finish("\uFB01 \uFB02")), "ligature characters become letters");
        check("\u0627\u0644".equals(PdfTextExtractor.finish("\uFEDF\uFE8D")), "Arabic presentation forms become letters (and are put in reading order)");
        check("a b\n\nc".equals(PdfTextExtractor.finish("a   b  \n\n\n\n c")), "spaces and empty lines are tidied");
        check("\u0645\u0631\u062D\u0628\u0627".equals(PdfTextExtractor.fixDirection("\u0627\u0628\u062D\u0631\u0645")), "right to left text in screen order is reversed");
        check("abc 123".equals(PdfTextExtractor.fixDirection("abc 123")), "left to right text is not changed");
        check("\u05D0\u05D1".equals(PdfTextExtractor.fixDirection("\u05D1\u05D0")), "Hebrew is reversed too");
        PdfReader r = PdfReader.open(new File(data, "many_pages.pdf"), "");
        long t0 = System.nanoTime();
        int chars = 0;
        for (int i = 0; i < r.pageCount(); i++) chars += r.pageText(i).length();
        r.close();
        double sec = (System.nanoTime() - t0) / 1e9;
        check(chars > 3000 && sec < 5, "120 pages read in " + String.format("%.2f", sec) + " s");
    }

    // ------------------------------------------------------------------ structure: object streams, damaged files

    static void structureTests() throws Exception {
        check(sameText("objstm", "plain", ""), "object streams and cross reference stream");
        check(sameText("linearized", "plain", ""), "linearized file");
        check(sameText("qdf", "plain", ""), "qdf (uncompressed) file");
        check(sameText("broken_startxref", "plain", ""), "wrong startxref is rebuilt");
        check(sameText("broken_truncated", "plain", ""), "truncated file is rebuilt");
        check(sameText("broken_noxref", "plain", ""), "file without cross reference table is rebuilt");
        check(sameText("broken_objstm_startxref", "plain", ""), "object streams with a wrong startxref are rebuilt");
        for (String bad : new String[]{"", "hello", "%PDF-1.4\n", "%PDF-1.4\n1 0 obj\n<< >>\nendobj\n"}) {
            try {
                PdfReader x = PdfReader.open(bad.getBytes("ISO-8859-1"), "");
                x.close();
                check(false, "not a PDF [" + bad + "] must be refused");
            } catch (PdfException e) {
                check(true, "not a PDF refused");
            }
        }
        // junk before the header
        byte[] plain = readFile(new File(data, "plain.pdf"));
        byte[] junk = new byte[plain.length + 100];
        System.arraycopy("junk junk junk junk\n\n\n".getBytes("ISO-8859-1"), 0, junk, 0, 22);
        System.arraycopy(plain, 0, junk, 22, plain.length);
        PdfReader jr = PdfReader.open(junk, "");
        check(norm(jr.pageText(0)).equals(expectedPages("plain")[0]), "junk before %PDF header");
        jr.close();
    }

    // ------------------------------------------------------------------ passwords

    static void encryptionTests() throws Exception {
        String[] enc = {"enc_rc4_40", "enc_rc4_128", "enc_aes128", "enc_aes256", "enc_aes256_r5", "enc_aes256_objstm", "enc_aes128_objstm"};
        for (String f : enc) {
            check(sameText(f, "plain", "user123"), f + " with the user password");
            check(sameText(f, "plain", "owner456"), f + " with the owner password");
            for (String bad : new String[]{"", "wrong", "user12", "user1234", "OWNER456"}) {
                try {
                    PdfReader x = PdfReader.open(new File(data, f + ".pdf"), bad);
                    x.close();
                    check(false, f + " must refuse the password [" + bad + "]");
                } catch (PdfPasswordException e) {
                    check(true, f + " refuses [" + bad + "]");
                }
            }
            PdfReader x = PdfReader.open(new File(data, f + ".pdf"), "user123");
            check(x.isEncrypted(), f + " is reported as encrypted");
            x.close();
        }
        check(sameText("enc_emptyuser", "plain", ""), "no user password, only an owner password (restricted file)");
        check(sameText("enc_emptyuser", "plain", "owner456"), "same file with the owner password");
        check(sameText("enc_unicode", "unicode_ttf", "user123"), "encrypted file with a TrueType font");
        check(sameText("broken_enc_startxref", "plain", "user123"), "damaged and encrypted");
        try {
            PdfReader x = PdfReader.open(new File(data, "broken_enc_startxref.pdf"), "nope");
            x.close();
            check(false, "damaged and encrypted must still check the password");
        } catch (PdfPasswordException e) {
            check(true, "damaged and encrypted still checks the password");
        }
        PdfReader plainR = PdfReader.open(new File(data, "plain.pdf"), "");
        check(!plainR.isEncrypted(), "plain file is not encrypted");
        plainR.close();
        check(sameText("plain", "plain", "any password does not matter"), "a password given for a file that has none");
    }

    // ------------------------------------------------------------------ unprotected copies

    static void copyTests() throws Exception {
        String[] all = {"enc_rc4_40", "enc_rc4_128", "enc_aes128", "enc_aes256", "enc_aes256_r5", "enc_aes256_objstm", "enc_aes128_objstm",
                "enc_unicode", "objstm", "linearized", "broken_truncated", "broken_noxref", "plain", "unicode_ttf", "form", "many_pages", "enc_emptyuser"};
        for (String f : all) {
            String exp = f.startsWith("enc_unicode") ? "unicode_ttf" : (f.equals("unicode_ttf") || f.equals("form") || f.equals("many_pages") ? f : "plain");
            File out = new File(outDir, f + "_copy.pdf");
            PdfReader r = PdfReader.open(new File(data, f + ".pdf"), f.startsWith("enc_") && !f.equals("enc_emptyuser") ? "user123" : "");
            r.saveUnprotectedCopy(out);
            r.close();
            try {
                PdfReader c = PdfReader.open(out, "");
                check(!c.isEncrypted(), f + ": the copy is not encrypted");
                String[] e = expectedPages(exp);
                boolean ok = c.pageCount() == e.length;
                for (int i = 0; ok && i < e.length; i++) ok = norm(c.pageText(i)).equals(e[i]);
                c.close();
                check(ok, f + ": the copy has the same pages and text");
            } catch (IOException ex) {
                check(false, f + ": the copy cannot be opened: " + ex);
            }
        }
    }
}
