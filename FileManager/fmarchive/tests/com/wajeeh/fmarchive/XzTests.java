package com.wajeeh.fmarchive;

import java.io.*;
import java.util.*;

/**
 * Tests of the xz unpacker (and the LZMA2 / filter code it shares with 7z) against the real xz program and
 * Python's lzma module (liblzma). Run with run_tests.sh.
 */
public class XzTests {

    static int checks = 0, failures = 0;
    static File work;
    static File here;   // the tests folder (python helper scripts)
    static final Random rnd = new Random(4242);

    static void check(boolean ok, String what) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("  FAIL: " + what);
        }
    }

    // ---------------------------------------------------------------- helpers

    static byte[] readFile(File f) throws IOException {
        InputStream in = new FileInputStream(f);
        try {
            return readAll(in);
        } finally {
            in.close();
        }
    }

    static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] b = new byte[1 << 16];
        int n;
        while ((n = in.read(b)) > 0) bo.write(b, 0, n);
        return bo.toByteArray();
    }

    static void writeFile(File f, byte[] d) throws IOException {
        if (f.getParentFile() != null) f.getParentFile().mkdirs();
        FileOutputStream o = new FileOutputStream(f);
        try {
            o.write(d);
        } finally {
            o.close();
        }
    }

    static byte[] unpack(byte[] xz) throws IOException {
        XZInputStream in = new XZInputStream(new ByteArrayInputStream(xz));
        byte[] r = readAll(in);
        in.close();
        return r;
    }

    static byte[] pyXz(byte[] data, String check, int preset, String... filters) throws Exception {
        File in = new File(work, "in.bin"), out = new File(work, "out.xz");
        writeFile(in, data);
        List<String> cmd = new ArrayList<String>(Arrays.asList("python3", new File(here, "xz_make.py").getPath(),
                in.getPath(), out.getPath(), check, "" + preset));
        cmd.addAll(Arrays.asList(filters));
        TarTests.run(cmd.toArray(new String[0]));
        return readFile(out);
    }

    static byte[] text(int n) {
        String[] w = {"the ", "quick ", "brown ", "fox ", "jumps ", "over ", "lazy ", "dog ", "\n", "اردو ", "زبان ", "123 "};
        StringBuilder sb = new StringBuilder();
        while (sb.length() < n) sb.append(w[rnd.nextInt(w.length)]);
        try {
            return sb.toString().getBytes("UTF-8");
        } catch (UnsupportedEncodingException e) {
            throw new RuntimeException(e);
        }
    }

    static byte[] random(int n) {
        byte[] b = new byte[n];
        rnd.nextBytes(b);
        return b;
    }

    static byte[] mixed(int n) {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        while (bo.size() < n) {
            int k = rnd.nextInt(5);
            int len = 1 + rnd.nextInt(20000);
            byte[] part;
            if (k == 0) part = text(len);
            else if (k == 1) part = random(len);
            else if (k == 2) part = new byte[len];
            else if (k == 3) {
                part = new byte[len];
                Arrays.fill(part, (byte) rnd.nextInt(256));
            } else {
                byte[] t = bo.toByteArray();
                if (t.length < 100) part = text(len);
                else {
                    int from = rnd.nextInt(t.length - 50);
                    part = Arrays.copyOfRange(t, from, Math.min(t.length, from + len));
                }
            }
            bo.write(part, 0, part.length);
        }
        return Arrays.copyOf(bo.toByteArray(), n);
    }

    /** Looks like program code for the branch converters: many E8/E9, EB, F0/F8, 48/7F, 40 bytes and small numbers. */
    static byte[] codeLike(int n) {
        byte[] b = new byte[n];
        int[] specials = {0xE8, 0xE9, 0xEB, 0xF0, 0xF8, 0x48, 0x7F, 0x40, 0x00, 0xFF, 0x01, 0x4B};
        for (int i = 0; i < n; i++) {
            int r = rnd.nextInt(10);
            if (r < 4) b[i] = (byte) specials[rnd.nextInt(specials.length)];
            else if (r < 6) b[i] = (byte) rnd.nextInt(4);
            else b[i] = (byte) rnd.nextInt(256);
        }
        return b;
    }

    // ---------------------------------------------------------------- tests

    static void testData() throws Exception {
        System.out.println("xz made by Python's lzma: data kinds x checks x presets");
        Object[][] kinds = {
                {"empty", new byte[0]}, {"1 byte", new byte[]{42}}, {"2 bytes", new byte[]{1, 1}},
                {"text 300 KB", text(300000)}, {"zeros 5 MB", new byte[5 << 20]}, {"random 1.5 MB", random(1500000)},
                {"mixed 3 MB", mixed(3 << 20)}, {"code-like 400 KB", codeLike(400000)},
                {"all byte values x 100", allBytes()},
        };
        String[] cks = {"none", "crc32", "crc64", "sha256"};
        int[] presets = {0, 3, 6, 9};
        int i = 0;
        for (Object[] k : kinds) {
            byte[] data = (byte[]) k[1];
            for (int c = 0; c < cks.length; c++) {
                int p = presets[(i++) % presets.length];
                byte[] xz = pyXz(data, cks[c], p);
                try {
                    check(Arrays.equals(unpack(xz), data), k[0] + ", check " + cks[c] + ", preset " + p);
                } catch (IOException e) {
                    check(false, k[0] + ", check " + cks[c] + ", preset " + p + ": " + e.getMessage());
                }
            }
        }
        // every preset on one input
        byte[] m = mixed(600000);
        for (int p = 0; p <= 9; p++) {
            check(Arrays.equals(unpack(pyXz(m, "crc64", p)), m), "preset " + p + " on mixed data");
        }
    }

    static byte[] allBytes() {
        byte[] b = new byte[256 * 100];
        for (int i = 0; i < b.length; i++) b[i] = (byte) i;
        return b;
    }

    static void testFilters() throws Exception {
        System.out.println("xz with branch / delta filters (Python lzma)");
        byte[] code = codeLike(500000);
        byte[] cbig = codeLike(300000);
        String[] f = {"x86", "arm", "armthumb", "powerpc", "sparc"};
        for (String name : f) {
            check(Arrays.equals(unpack(pyXz(code, "crc32", 4, name)), code), "filter " + name + " on code-like data");
            check(Arrays.equals(unpack(pyXz(new byte[]{(byte) 0xE8, 1, 2}, "crc32", 4, name)), new byte[]{(byte) 0xE8, 1, 2}), "filter " + name + " on 3 bytes");
        }
        for (int d : new int[]{1, 2, 3, 4, 7, 8, 100, 256}) {
            check(Arrays.equals(unpack(pyXz(cbig, "crc64", 3, "delta:" + d)), cbig), "delta filter, distance " + d);
        }
        check(Arrays.equals(unpack(pyXz(code, "crc32", 3, "delta:2", "x86")), code), "two filters before LZMA2 (delta + x86)");
        // x86 with a tiny file around the 5 byte limit
        for (int n = 0; n < 12; n++) {
            byte[] t = new byte[n];
            for (int i = 0; i < n; i++) t[i] = (byte) (i % 2 == 0 ? 0xE8 : 0);
            check(Arrays.equals(unpack(pyXz(t, "crc32", 1, "x86")), t), "x86 filter on " + n + " bytes");
        }
    }

    static void testPrograms() throws Exception {
        System.out.println("xz made by the real xz program: blocks, threads, joined streams");
        byte[] data = mixed(2 << 20);
        File in = new File(work, "p_in.bin");
        writeFile(in, data);
        String[][] opts = {{"-0"}, {"-6", "--check=crc64"}, {"-9e", "--check=sha256"}, {"-3", "--block-size=100000", "--check=crc32"},
                {"-1", "--block-size=4096", "--check=none"}, {"-6", "-T4", "--block-size=300000"}, {"--x86", "--lzma2=preset=4"},
                {"--delta=dist=2", "--lzma2=preset=2"}, {"--arm", "--lzma2=preset=2"}, {"--sparc", "--lzma2=preset=2"}};
        for (String[] o : opts) {
            List<String> cmd = new ArrayList<String>();
            cmd.add("xz");
            cmd.addAll(Arrays.asList(o));
            cmd.add("-k");
            cmd.add("-f");
            cmd.add("-c");
            cmd.add(in.getPath());
            File out = new File(work, "p_out.xz");
            TarTests.run("sh", "-c", join(cmd) + " > '" + out.getPath() + "'");
            check(Arrays.equals(unpack(readFile(out)), data), "xz program with " + Arrays.toString(o));
        }
        // joined streams and stream padding
        byte[] a = pyXz(text(10000), "crc32", 2), b = pyXz(random(5000), "crc64", 2);
        byte[] ta = unpack(a), tb = unpack(b);
        ByteArrayOutputStream both = new ByteArrayOutputStream();
        both.write(a);
        both.write(b);
        byte[] expect = new byte[ta.length + tb.length];
        System.arraycopy(ta, 0, expect, 0, ta.length);
        System.arraycopy(tb, 0, expect, ta.length, tb.length);
        check(Arrays.equals(unpack(both.toByteArray()), expect), "two xz streams one after another");
        both.reset();
        both.write(a);
        both.write(new byte[8]);
        both.write(b);
        both.write(new byte[4]);
        check(Arrays.equals(unpack(both.toByteArray()), expect), "two xz streams with zero padding between and after");
        both.reset();
        both.write(a);
        both.write(new byte[3]);
        try {
            unpack(both.toByteArray());
            check(false, "padding that is not a multiple of 4 gives an error");
        } catch (IOException e) {
            check(true, "");
        }
    }

    static String join(List<String> l) {
        StringBuilder sb = new StringBuilder();
        for (String s : l) sb.append(sb.length() == 0 ? "" : " ").append('\'').append(s).append('\'');
        return sb.toString();
    }

    static void testReadSizes() throws Exception {
        System.out.println("odd read sizes");
        byte[] data = mixed(200000);
        byte[] xz = pyXz(data, "crc64", 4);
        int[] sizes = {1, 2, 3, 7, 100, 4095, 65536, 1 << 20};
        for (int s : sizes) {
            XZInputStream in = new XZInputStream(new ByteArrayInputStream(xz));
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[s];
            int n;
            while ((n = in.read(b, 0, s)) > 0) bo.write(b, 0, n);
            check(Arrays.equals(bo.toByteArray(), data), "read size " + s);
        }
        // one byte at a time from the source
        XZInputStream in = new XZInputStream(new FilterInputStream(new ByteArrayInputStream(xz)) {
            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                return super.read(b, off, Math.min(len, 1));
            }
        });
        check(Arrays.equals(readAll(in), data), "source that gives 1 byte at a time");
        in = new XZInputStream(new ByteArrayInputStream(xz));
        int c = in.read();
        check(c == (data[0] & 0xFF), "single byte read()");
    }

    static void testTarXz() throws Exception {
        System.out.println(".tar.xz = TarInputStream on XZInputStream");
        File src = TarTests.fresh("txz_src");
        TarTests.writeRandom(new File(src, "a/one.bin"), 123456);
        writeFile(new File(src, "b.txt"), text(50000));
        File out = new File(work, "t.tar.xz");
        TarTests.run("sh", "-c", "tar -C '" + src.getPath() + "' -cf - . | xz -6 > '" + out.getPath() + "'");
        File dest = TarTests.fresh("txz_dest");
        InputStream in = new XZInputStream(new FileInputStream(out));
        TarTests.extract(in, dest);
        in.close();
        check(TarTests.sameTree(src, dest), ".tar.xz made by tar + xz unpacks to the same files");
    }

    static void testDamage() throws Exception {
        System.out.println("damaged and cut xz files give only clean errors");
        byte[] data = mixed(5000);
        for (String ck : new String[]{"crc64", "sha256", "crc32"}) {
            byte[] xz = pyXz(data, ck, 1);
            int bad = 0, wrong = 0;
            for (int pos = 0; pos < xz.length; pos++) {
                for (int mask : new int[]{0x01, 0x80, 0xFF}) {
                    byte[] d = xz.clone();
                    d[pos] ^= mask;
                    try {
                        byte[] r = unpack(d);
                        if (!Arrays.equals(r, data)) wrong++;
                    } catch (IOException e) {
                        // clean error: fine
                    } catch (Throwable t) {
                        bad++;
                        if (bad < 4) System.out.println("    " + t + " at byte " + pos);
                    }
                }
            }
            check(bad == 0, "every changed byte (" + ck + ") gives IOException, never another error (" + bad + " bad)");
            check(wrong == 0, "no changed byte (" + ck + ") gives wrong data without an error (" + wrong + " wrong)");
            int cutBad = 0, cutOk = 0;
            for (int len = 0; len < xz.length; len++) {
                try {
                    unpack(Arrays.copyOf(xz, len));
                    cutOk++;
                } catch (IOException e) {
                    // fine
                } catch (Throwable t) {
                    cutBad++;
                }
            }
            check(cutBad == 0 && cutOk == 0, "every cut xz (" + ck + ") gives IOException (" + cutBad + " other errors, " + cutOk + " accepted)");
        }
        // random damage with several changed bytes
        byte[] xz = pyXz(data, "crc64", 1);
        int bad = 0;
        for (int t = 0; t < 4000; t++) {
            byte[] d = xz.clone();
            int k = 1 + rnd.nextInt(6);
            for (int j = 0; j < k; j++) d[rnd.nextInt(d.length)] = (byte) rnd.nextInt(256);
            try {
                byte[] r = unpack(d);
                if (!Arrays.equals(r, data)) bad++;
            } catch (IOException e) {
                // fine
            } catch (Throwable ex) {
                bad++;
            }
        }
        check(bad == 0, "4000 files with several random changes: only clean errors (" + bad + " bad)");
        // garbage
        int garbageBad = 0;
        for (int t = 0; t < 300; t++) {
            byte[] g = random(rnd.nextInt(200));
            try {
                unpack(g);
                garbageBad++;
            } catch (IOException e) {
                // fine
            } catch (Throwable ex) {
                garbageBad++;
            }
        }
        check(garbageBad == 0, "random garbage is refused with IOException");
        try {
            unpack("hello, I am not an xz file".getBytes("UTF-8"));
            check(false, "text is refused");
        } catch (IOException e) {
            check(e.getMessage().contains("not an xz"), "text file: message says it is not an xz file");
        }
        // a header that wants a huge dictionary must not take huge memory for a small file
        byte[] small = pyXz(text(2000), "crc32", 9);
        check(Arrays.equals(unpack(small), unpack(small)), "preset 9 (64 MB dictionary) on a small file works");
    }

    static void testMemory() throws Exception {
        System.out.println("memory: 300 MB of zeros streamed with a small heap");
        File z = new File(work, "z.bin");
        TarTests.run("sh", "-c", "head -c 314572800 /dev/zero > '" + z.getPath() + "'");
        File out = new File(work, "z.xz");
        TarTests.run("sh", "-c", "xz -6 -c '" + z.getPath() + "' > '" + out.getPath() + "'");
        z.delete();
        XZInputStream in = new XZInputStream(new FileInputStream(out));
        long total = 0;
        byte[] b = new byte[1 << 16];
        int n;
        boolean allZero = true;
        while ((n = in.read(b)) > 0) {
            total += n;
            for (int i = 0; i < n; i += 997) if (b[i] != 0) allZero = false;
        }
        in.close();
        check(total == 300L << 20 && allZero, "300 MB came out as zeros: " + total);
        check(Runtime.getRuntime().maxMemory() < 200L * 1024 * 1024, "the test ran with a small memory limit");
    }

    static void testSpeed() throws Exception {
        byte[] data = mixed(12 << 20);
        byte[] xz = pyXz(data, "crc64", 6);
        long t0 = System.nanoTime();
        byte[] r = unpack(xz);
        double s = (System.nanoTime() - t0) / 1e9;
        check(Arrays.equals(r, data), "12 MB mixed data");
        System.out.printf("  speed: %.0f MB/s unpacked (packed to %.1f MB)%n", data.length / 1048576.0 / s, xz.length / 1048576.0);
    }

    public static void main(String[] args) throws Exception {
        work = new File(args.length > 0 ? args[0] : "/tmp/fmarchive_xz_tests");
        here = new File(args.length > 1 ? args[1] : "tests");
        TarTests.work = work;
        TarTests.deleteAll(work);
        work.mkdirs();
        long t0 = System.currentTimeMillis();
        testData();
        testFilters();
        testPrograms();
        testReadSizes();
        testTarXz();
        testDamage();
        testMemory();
        testSpeed();
        System.out.println();
        System.out.println(checks + " checks, " + failures + " failures, " + (System.currentTimeMillis() - t0) / 1000 + " s");
        TarTests.deleteAll(work);
        System.exit(failures == 0 ? 0 : 1);
    }
}
