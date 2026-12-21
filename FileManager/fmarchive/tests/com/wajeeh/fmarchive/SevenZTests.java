package com.wajeeh.fmarchive;

import java.io.*;
import java.util.*;
import java.util.zip.CRC32;

/**
 * Tests of our 7z reader and writer (and the LZMA encoder). Archives made by py7zr (an independent
 * implementation) must open with our reader, and archives made by our writer must open with py7zr.
 * Needs Python 3 with py7zr (pip install py7zr). Run with run_tests.sh.
 */
public class SevenZTests {

    static int checks = 0, failures = 0;
    static File work, here;
    static final Random rnd = new Random(99);

    static void check(boolean ok, String what) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("  FAIL: " + what);
        }
    }

    // ---------------------------------------------------------------- helpers

    static void writeAll(SevenZWriter w, File f, String name) throws IOException {
        if (f.isDirectory()) {
            w.putEntry(name, f.lastModified(), true);
            w.closeEntry();
            File[] k = f.listFiles();
            Arrays.sort(k);
            for (File c : k) writeAll(w, c, name + "/" + c.getName());
        } else {
            w.putEntry(name, f.lastModified(), false);
            InputStream in = new FileInputStream(f);
            try {
                byte[] b = new byte[10000];
                int n;
                while ((n = in.read(b)) > 0) w.write(b, 0, n);
            } finally {
                in.close();
            }
            w.closeEntry();
        }
    }

    static void make7z(File src, File out, int dict) throws IOException {
        SevenZWriter w = new SevenZWriter(out, dict);
        try {
            writeAll(w, src, "tree");
            w.finish();
        } finally {
            w.close();
        }
    }

    static void extract(File arc, File dest, String pw) throws IOException {
        SevenZReader r = new SevenZReader(arc, pw);
        try {
            SevenZEntry e;
            byte[] b = new byte[8192];
            while ((e = r.getNextEntry()) != null) {
                File f = new File(dest, e.getName());
                if (e.isDirectory()) {
                    f.mkdirs();
                    continue;
                }
                f.getParentFile().mkdirs();
                OutputStream o = new FileOutputStream(f);
                try {
                    int n;
                    while ((n = r.read(b, 0, b.length)) > 0) o.write(b, 0, n);
                } finally {
                    o.close();
                }
            }
        } finally {
            r.close();
        }
    }

    static File makeTree(String name) throws IOException {
        File d = TarTests.fresh(name);
        File t = new File(d, "tree");
        new File(t, "emptydir").mkdirs();
        new File(t, "sub/deep").mkdirs();
        XzTests.writeFile(new File(t, "a.txt"), XzTests.text(250000));
        XzTests.writeFile(new File(t, "empty.txt"), new byte[0]);
        XzTests.writeFile(new File(t, "sub/one.bin"), new byte[]{7});
        XzTests.writeFile(new File(t, "sub/rand.bin"), XzTests.random(300000));
        XzTests.writeFile(new File(t, "sub/mixed.bin"), XzTests.mixed(400000));
        XzTests.writeFile(new File(t, "sub/code.bin"), XzTests.codeLike(200000));
        XzTests.writeFile(new File(t, "sub/deep/\u0632\u0628\u0627\u0646_\u0627\u0631\u062f\u0648.txt"), XzTests.text(30000));
        XzTests.writeFile(new File(t, "sub/deep/name with spaces & symbols (1).dat"), XzTests.random(1000));
        return t;
    }

    static byte[] pack1(byte[] data, int dict) throws IOException {
        File f = new File(work, "one.7z");
        SevenZWriter w = new SevenZWriter(f, dict);
        try {
            w.putEntry("f.bin", 1700000000000L, false);
            w.write(data, 0, data.length);
            w.closeEntry();
            w.finish();
        } finally {
            w.close();
        }
        SevenZReader r = new SevenZReader(f);
        try {
            SevenZEntry e = r.getNextEntry();
            if (e == null) return null;
            if (data.length == 0 && e.hasStream()) throw new IOException("empty file got a stream");
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[7000];
            int n;
            while ((n = r.read(b, 0, b.length)) > 0) bo.write(b, 0, n);
            if (r.getNextEntry() != null) throw new IOException("more than one entry");
            return bo.toByteArray();
        } finally {
            r.close();
        }
    }

    // ---------------------------------------------------------------- tests

    static void testPy7zrMethods() throws Exception {
        System.out.println("archives made by py7zr (many methods) open with our reader");
        File t = makeTree("m_src");
        File outDir = TarTests.fresh("m_arc");
        TarTests.run("python3", new File(here, "make_7z_fixtures.py").getPath(), t.getPath(), outDir.getPath());
        File[] arcs = outDir.listFiles();
        Arrays.sort(arcs);
        check(arcs.length >= 17, "py7zr made the archives: " + arcs.length);
        for (File a : arcs) {
            String pw = null;
            if (a.getName().equals("p_aes.7z")) pw = "s\u00e9cret \u067e\u0627\u0633";
            if (a.getName().equals("p_aes_hdr.7z")) pw = "abc";
            File dest = TarTests.fresh("m_out");
            try {
                extract(a, dest, pw);
                check(TarTests.sameTree(t, new File(dest, "tree")), a.getName());
            } catch (IOException e) {
                check(false, a.getName() + ": " + e.getMessage());
            }
        }
    }

    static void testWriter() throws Exception {
        System.out.println("archives made by our writer open with our reader and with py7zr");
        File t = makeTree("w_src");
        for (int dict : new int[]{1 << 22, 1 << 16}) {
            File arc = new File(work, "w_" + dict + ".7z");
            make7z(t, arc, dict);
            File d1 = TarTests.fresh("w_out1");
            extract(arc, d1, null);
            check(TarTests.sameTree(t, new File(d1, "tree")), "our reader, dictionary " + dict);
            File d2 = TarTests.fresh("w_out2");
            TarTests.run("python3", new File(here, "extract_7z.py").getPath(), arc.getPath(), d2.getPath());
            check(TarTests.sameTree(t, new File(d2, "tree")), "py7zr, dictionary " + dict);
        }
        // entries: names, sizes, folders, times
        File arc = new File(work, "w_" + (1 << 22) + ".7z");
        SevenZReader r = new SevenZReader(arc);
        int dirs = 0, files = 0;
        boolean times = true;
        for (SevenZEntry e : r.getEntries()) {
            if (e.isDirectory()) dirs++;
            else files++;
            if (!e.hasLastModified() || e.getLastModified() < 1000000000000L) times = false;
        }
        r.close();
        check(dirs == 4 && files == 8, "4 folders and 8 files: " + dirs + "/" + files);
        check(times, "modified times are kept");
        // empty archive and only-empty entries
        File e1 = new File(work, "empty.7z");
        SevenZWriter w = new SevenZWriter(e1);
        w.finish();
        w.close();
        r = new SevenZReader(e1);
        check(r.getNextEntry() == null, "archive without entries");
        r.close();
        File e2 = new File(work, "onlyempty.7z");
        w = new SevenZWriter(e2);
        w.putEntry("d", 1700000000000L, true);
        w.closeEntry();
        w.putEntry("d/e.txt", 1700000000000L, false);
        w.closeEntry();
        w.finish();
        w.close();
        r = new SevenZReader(e2);
        SevenZEntry a = r.getNextEntry(), b = r.getNextEntry();
        check(a != null && a.isDirectory() && b != null && !b.isDirectory() && b.getSize() == 0 && r.getNextEntry() == null, "folder and empty file only");
        r.close();
        File d3 = TarTests.fresh("w_out3");
        TarTests.run("python3", new File(here, "extract_7z.py").getPath(), e2.getPath(), d3.getPath());
        check(new File(d3, "d/e.txt").isFile(), "py7zr opens the archive with empty entries only");
        // skipping entries: read only the last file of a solid archive
        r = new SevenZReader(arc);
        SevenZEntry last = null, e;
        while ((e = r.getNextEntry()) != null) last = e;
        r.close();
        check(last != null, "going through entries without reading data");
    }

    static void testEncoder() throws Exception {
        System.out.println("LZMA encoder: many sizes and patterns, window sliding");
        for (int n = 0; n <= 40; n++) {
            byte[] d = XzTests.text(Math.max(n, 1));
            d = Arrays.copyOf(d, n);
            check(Arrays.equals(pack1(d, 1 << 20), d), "text of " + n + " bytes");
        }
        for (int n : new int[]{255, 256, 257, 272, 273, 274, 275, 1000, 65535, 65536, 65537}) {
            byte[] z = new byte[n];
            check(Arrays.equals(pack1(z, 1 << 20), z), n + " zero bytes (longest matches)");
        }
        byte[] all = new byte[1 << 20];
        for (int i = 0; i < all.length; i++) all[i] = (byte) (i * 31 + (i >> 8));
        check(Arrays.equals(pack1(all, 1 << 22), all), "regular pattern 1 MB");
        // far matches: a random block repeated at a long distance (high distance slots, align bits)
        byte[] blk = XzTests.random(5000);
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        bo.write(blk);
        byte[] filler = XzTests.random(3900000);
        bo.write(filler);
        bo.write(blk);
        byte[] far = bo.toByteArray();
        check(Arrays.equals(pack1(far, 1 << 22), far), "match 3.9 MB back");
        // window sliding: more data than dictionary + buffer
        byte[] big = XzTests.mixed(14 << 20);
        check(Arrays.equals(pack1(big, 1 << 22), big), "14 MB mixed, 4 MB dictionary (window slides)");
        byte[] mid = XzTests.mixed(5 << 20);
        check(Arrays.equals(pack1(mid, 1 << 16), mid), "5 MB mixed, 64 KB dictionary (slides often)");
        check(Arrays.equals(pack1(new byte[12 << 20], 1 << 22), new byte[12 << 20]), "12 MB of zeros");
        byte[] rr = XzTests.random(6 << 20);
        check(Arrays.equals(pack1(rr, 1 << 22), rr), "6 MB random");
        // repeated random block closer than the dictionary after a slide
        ByteArrayOutputStream rep = new ByteArrayOutputStream();
        byte[] unit = XzTests.random(100000);
        for (int i = 0; i < 60; i++) rep.write(unit);
        byte[] repd = rep.toByteArray();
        check(Arrays.equals(pack1(repd, 1 << 21), repd), "6 MB made of one repeated 100 KB block");
        // compression is real
        byte[] txt = XzTests.text(2 << 20);
        File f = new File(work, "ratio.7z");
        SevenZWriter w = new SevenZWriter(f);
        w.putEntry("t", 0, false);
        w.write(txt, 0, txt.length);
        w.closeEntry();
        w.finish();
        w.close();
        check(f.length() < txt.length / 5, "text 2 MB packs to under 20%: " + f.length());
        // writing in odd pieces gives the same file content
        byte[] data = XzTests.mixed(700000);
        File f1 = new File(work, "pieces.7z");
        w = new SevenZWriter(f1);
        w.putEntry("t", 5, false);
        int p = 0;
        while (p < data.length) {
            int n = Math.min(1 + rnd.nextInt(50000), data.length - p);
            w.write(data, p, n);
            p += n;
        }
        w.closeEntry();
        w.finish();
        w.close();
        File f2 = new File(work, "whole.7z");
        w = new SevenZWriter(f2);
        w.putEntry("t", 5, false);
        w.write(data, 0, data.length);
        w.closeEntry();
        w.finish();
        w.close();
        check(Arrays.equals(XzTests.readFile(f1), XzTests.readFile(f2)), "same archive whatever the piece sizes");
    }

    static void testPasswords() throws Exception {
        System.out.println("passwords");
        File t = makeTree("p_src");
        File outDir = TarTests.fresh("p_arc");
        TarTests.run("python3", new File(here, "make_7z_fixtures.py").getPath(), t.getPath(), outDir.getPath());
        File aes = new File(outDir, "p_aes.7z"), hdr = new File(outDir, "p_aes_hdr.7z");
        try {
            extract(aes, TarTests.fresh("p_o1"), null);
            check(false, "no password for encrypted data");
        } catch (SevenZPasswordException e) {
            check(!e.wrong, "no password: needs a password");
        }
        try {
            extract(aes, TarTests.fresh("p_o2"), "wrong");
            check(false, "wrong password for encrypted data");
        } catch (SevenZPasswordException e) {
            check(e.wrong, "wrong password is reported as wrong");
        }
        try {
            new SevenZReader(hdr, null).close();
            check(false, "no password for encrypted names");
        } catch (SevenZPasswordException e) {
            check(!e.wrong, "encrypted names, no password");
        }
        for (String pw : new String[]{"zzz", "", "abcd", "ABC"}) {
            try {
                new SevenZReader(hdr, pw).close();
                check(false, "wrong password '" + pw + "' for encrypted names");
            } catch (SevenZPasswordException e) {
                check(e.wrong, "encrypted names, wrong password '" + pw + "'");
            }
        }
    }

    static void fixCrcs(byte[] a) {
        long off = le64(a, 12), size = le64(a, 20);
        CRC32 c = new CRC32();
        c.update(a, (int) (32 + off), (int) size);
        put32(a, 28, (int) c.getValue());
        CRC32 s = new CRC32();
        s.update(a, 12, 20);
        put32(a, 8, (int) s.getValue());
    }

    static long le64(byte[] a, int o) {
        long v = 0;
        for (int i = 7; i >= 0; i--) v = (v << 8) | (a[o + i] & 0xFF);
        return v;
    }

    static void put32(byte[] a, int o, int v) {
        for (int i = 0; i < 4; i++) a[o + i] = (byte) (v >>> (8 * i));
    }

    /** Opens and reads everything. Only IOException is allowed. Returns 0 clean, 1 IOException, 2 other problem. */
    static int tryRead(byte[] arc, String pw) {
        File f = new File(work, "fz.7z");
        try {
            XzTests.writeFile(f, arc);
            SevenZReader r = new SevenZReader(f, pw);
            try {
                byte[] b = new byte[4096];
                long total = 0;
                while (r.getNextEntry() != null) {
                    int n;
                    while ((n = r.read(b, 0, b.length)) > 0) total += n;
                    if (total > (64L << 20)) return 1;
                }
            } finally {
                r.close();
            }
            return 0;
        } catch (IOException e) {
            return 1;
        } catch (Throwable t) {
            System.out.println("    " + t);
            return 2;
        }
    }

    static void testDamage() throws Exception {
        System.out.println("damaged and cut 7z files give only clean errors");
        File src = TarTests.fresh("d_src");
        XzTests.writeFile(new File(src, "tree/a.txt"), XzTests.text(3000));
        XzTests.writeFile(new File(src, "tree/b.bin"), XzTests.random(500));
        XzTests.writeFile(new File(src, "tree/sub/c.txt"), XzTests.text(1500));
        new File(src, "tree/emptydir").mkdirs();
        File arc = new File(work, "d.7z");
        SevenZWriter w = new SevenZWriter(arc);
        writeAll(w, new File(src, "tree"), "tree");
        w.finish();
        w.close();
        byte[] mine = XzTests.readFile(arc);
        File outDir = TarTests.fresh("d_arc");
        TarTests.run("python3", new File(here, "make_7z_fixtures.py").getPath(), src.getPath(), outDir.getPath());
        List<byte[]> bases = new ArrayList<byte[]>();
        bases.add(mine);
        for (String n : new String[]{"p_lzma2.7z", "p_bzip2.7z", "p_deflate.7z", "p_copy.7z", "p_x86.7z"}) bases.add(XzTests.readFile(new File(outDir, n)));
        int bad = 0, total = 0;
        for (byte[] base : bases) {
            // 1) every single byte changed, CRCs of the headers repaired (so the header parser is really tested)
            for (int pos = 0; pos < base.length; pos++) {
                byte[] d = base.clone();
                d[pos] ^= 0x55;
                if (pos >= 32 + le64(base, 12)) fixCrcs(d);
                total++;
                if (tryRead(d, null) == 2) bad++;
            }
            // 2) random changes in the header with repaired CRCs
            long hoff = 32 + le64(base, 12);
            int hlen = (int) le64(base, 20);
            for (int t = 0; t < 1500; t++) {
                byte[] d = base.clone();
                int k = 1 + rnd.nextInt(4);
                for (int j = 0; j < k; j++) d[(int) hoff + rnd.nextInt(hlen)] = (byte) rnd.nextInt(256);
                fixCrcs(d);
                total++;
                if (tryRead(d, null) == 2) bad++;
            }
            // 3) cut files
            for (int len = 0; len < base.length; len += 1 + base.length / 400) {
                total++;
                if (tryRead(Arrays.copyOf(base, len), null) == 0) bad++;
            }
        }
        check(bad == 0, total + " damaged / cut files: only clean errors, no wrong success (" + bad + " bad)");
        check(tryRead(new byte[0], null) == 1 && tryRead("not a 7z file at all, just some text that is long enough".getBytes("UTF-8"), null) == 1, "text and empty files are refused");
        byte[] encHdr = XzTests.readFile(new File(outDir, "p_aes_hdr.7z"));
        int bad2 = 0;
        for (int t = 0; t < 300; t++) {
            byte[] d = encHdr.clone();
            int hoff = (int) (32 + le64(d, 12));
            d[hoff + rnd.nextInt((int) le64(d, 20))] ^= (byte) (1 + rnd.nextInt(255));
            fixCrcs(d);
            if (tryRead(d, "abc") == 2) bad2++;
        }
        check(bad2 == 0, "damaged encrypted header: only clean errors (" + bad2 + " bad)");
    }

    static void testSpeed() throws Exception {
        byte[] data = XzTests.mixed(10 << 20);
        File f = new File(work, "speed.7z");
        long t0 = System.nanoTime();
        SevenZWriter w = new SevenZWriter(f);
        w.putEntry("x", 0, false);
        w.write(data, 0, data.length);
        w.closeEntry();
        w.finish();
        w.close();
        double ws = (System.nanoTime() - t0) / 1e9;
        t0 = System.nanoTime();
        SevenZReader r = new SevenZReader(f);
        r.getNextEntry();
        byte[] b = new byte[65536];
        long n = 0;
        int k;
        while ((k = r.read(b, 0, b.length)) > 0) n += k;
        r.close();
        double rs = (System.nanoTime() - t0) / 1e9;
        check(n == data.length, "10 MB read back");
        System.out.printf("  speed: pack %.1f MB/s, unpack %.0f MB/s (10 MB mixed -> %.1f MB)%n", 10 / ws, 10 / rs, f.length() / 1048576.0);
    }

    public static void main(String[] args) throws Exception {
        work = new File(args.length > 0 ? args[0] : "/tmp/fmarchive_7z_tests");
        here = new File(args.length > 1 ? args[1] : "tests");
        TarTests.work = work;
        TarTests.deleteAll(work);
        work.mkdirs();
        long t0 = System.currentTimeMillis();
        testPy7zrMethods();
        testWriter();
        testEncoder();
        testPasswords();
        testDamage();
        testSpeed();
        System.out.println();
        System.out.println(checks + " checks, " + failures + " failures, " + (System.currentTimeMillis() - t0) / 1000 + " s");
        TarTests.deleteAll(work);
        System.exit(failures == 0 ? 0 : 1);
    }
}
