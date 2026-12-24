package com.wajeeh.fmarchive;

import java.io.*;
import java.util.*;

/** Tests of the bzip2 unpacker against the real bzip2 program and Python's bz2. Run with run_tests.sh. */
public class BZip2Tests {

    static int checks = 0, failures = 0;
    static File work;
    static final Random rnd = new Random(777);

    static void check(boolean ok, String what) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("  FAIL: " + what);
        }
    }

    static byte[] compress(byte[] data, int level) throws Exception {
        File in = new File(work, "c_in.bin");
        File out = new File(work, "c_out.bz2");
        try (FileOutputStream fo = new FileOutputStream(in)) {
            fo.write(data);
        }
        TarTests.run("sh", "-c", "bzip2 -" + level + " -c '" + in.getPath() + "' > '" + out.getPath() + "'");
        return readFile(out);
    }

    static byte[] readFile(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[1 << 16];
            int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            return bo.toByteArray();
        }
    }

    static byte[] unpack(byte[] bz) throws IOException {
        BZip2InputStream in = new BZip2InputStream(new ByteArrayInputStream(bz));
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] b = new byte[1 << 16];
        int n;
        while ((n = in.read(b)) > 0) bo.write(b, 0, n);
        in.close();
        return bo.toByteArray();
    }

    /** The data comes out in many different read sizes, the source gives the bytes one at a time or in big pieces. */
    static byte[] unpackSlowly(byte[] bz, int readSize, final int sourceChunk) throws IOException {
        InputStream src = new InputStream() {
            int pos = 0;
            @Override public int read() { return pos < bz.length ? bz[pos++] & 0xFF : -1; }
            @Override public int read(byte[] b, int off, int len) {
                if (pos >= bz.length) return -1;
                int n = Math.min(Math.min(len, sourceChunk), bz.length - pos);
                System.arraycopy(bz, pos, b, off, n);
                pos += n;
                return n;
            }
        };
        BZip2InputStream in = new BZip2InputStream(src);
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] b = new byte[readSize];
        int n;
        while ((n = in.read(b, 0, readSize)) > 0) bo.write(b, 0, n);
        return bo.toByteArray();
    }

    static byte[] text(int size) {
        String para = "The quick brown fox jumps over the lazy dog. \u0627\u0631\u062f\u0648 \u0632\u0628\u0627\u0646 \u0645\u06cc\u06ba "
                + "\u0644\u06a9\u06be\u0627 \u06c1\u0648\u0627 \u0645\u062a\u0646. 0123456789 ";
        byte[] p;
        try {
            p = para.getBytes("UTF-8");
        } catch (UnsupportedEncodingException e) {
            throw new RuntimeException(e);
        }
        byte[] out = new byte[size];
        for (int i = 0; i < size; i++) out[i] = p[(i + (i / 977)) % p.length];
        return out;
    }

    static byte[] runs(int len, int value) {
        byte[] b = new byte[len + 2];
        Arrays.fill(b, 0, len, (byte) value);
        b[len] = 'y';
        b[len + 1] = 'z';
        return b;
    }

    static boolean same(byte[] a, byte[] b) {
        return Arrays.equals(a, b);
    }

    // ------------------------------------------------------------------ many kinds of data, all levels

    static void testData() throws Exception {
        System.out.println("Data: many kinds of data, bzip2 levels 1 to 9");
        List<String> names = new ArrayList<String>();
        List<byte[]> sets = new ArrayList<byte[]>();
        names.add("empty"); sets.add(new byte[0]);
        names.add("one byte"); sets.add(new byte[]{'a'});
        names.add("hello"); sets.add("hello world\n".getBytes("UTF-8"));
        names.add("text 1 MB"); sets.add(text(1 << 20));
        names.add("zeros 10 MB"); sets.add(new byte[10 << 20]);
        byte[] r = new byte[3 << 20];
        rnd.nextBytes(r);
        names.add("random 3 MB"); sets.add(r);
        int[] runLens = {1, 2, 3, 4, 5, 6, 7, 8, 9, 255, 256, 257, 258, 259, 260, 300, 1000, 65536, 100000, 899999, 900000, 1000000};
        for (int len : runLens) {
            names.add("run of " + len); sets.add(runs(len, 'x'));
        }
        byte[] all = new byte[256 * 100];
        for (int i = 0; i < all.length; i++) all[i] = (byte) i;
        names.add("all byte values"); sets.add(all);
        byte[] ab = new byte[1000000];
        for (int i = 0; i < ab.length; i++) ab[i] = (byte) ('a' + (i & 1));
        names.add("abab..."); sets.add(ab);
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        for (int i = 0; i < 400000; i++) {
            int v = rnd.nextInt(5) == 0 ? rnd.nextInt(256) : 'q';
            int times = 1 + rnd.nextInt(6);
            for (int k = 0; k < times; k++) bo.write(v);
        }
        names.add("short runs everywhere"); sets.add(bo.toByteArray());
        byte[] mixed = new byte[20 << 20];
        byte[] t = text(20 << 20);
        for (int i = 0; i < mixed.length; i++) mixed[i] = (i / 4096) % 3 == 0 ? (byte) rnd.nextInt(256) : t[i];
        names.add("mixed 20 MB"); sets.add(mixed);

        int[] allLevels = {1, 2, 3, 4, 5, 6, 7, 8, 9};
        for (int i = 0; i < sets.size(); i++) {
            byte[] data = sets.get(i);
            int[] levels = data.length > (4 << 20) ? new int[]{1, 9} : allLevels;
            for (int lvl : levels) {
                byte[] bz = compress(data, lvl);
                check(same(unpack(bz), data), names.get(i) + " at level " + lvl);
            }
        }
        // different read sizes and slow sources
        byte[] data = text(300000);
        byte[] bz = compress(data, 1);
        int[] sizes = {1, 7, 100, 4096, 65536};
        int[] chunks = {1, 3, 1000, 1 << 20};
        for (int s : sizes) {
            for (int c : chunks) {
                if (s == 1 && c == 1) {
                    // one byte at a time from both sides: use a small data set
                    byte[] small = text(2000);
                    check(same(unpackSlowly(compress(small, 9), 1, 1), small), "one byte at a time, small data");
                    continue;
                }
                check(same(unpackSlowly(bz, s, c), data), "read size " + s + ", source chunks of " + c);
            }
        }
        // read() one byte at a time
        BZip2InputStream one = new BZip2InputStream(new ByteArrayInputStream(compress(text(5000), 1)));
        ByteArrayOutputStream bo2 = new ByteArrayOutputStream();
        int v;
        while ((v = one.read()) >= 0) bo2.write(v);
        check(same(bo2.toByteArray(), text(5000)), "read() one byte at a time");
    }

    // ------------------------------------------------------------------ several streams, Python, garbage after the data

    static void testStreams() throws Exception {
        System.out.println("Streams: joined streams, Python bz2, garbage at the end");
        byte[] a = text(500000);
        byte[] b = new byte[300000];
        rnd.nextBytes(b);
        byte[] c = "end".getBytes("UTF-8");
        ByteArrayOutputStream joined = new ByteArrayOutputStream();
        joined.write(compress(a, 1));
        joined.write(compress(b, 9));
        joined.write(compress(c, 5));
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        all.write(a);
        all.write(b);
        all.write(c);
        check(same(unpack(joined.toByteArray()), all.toByteArray()), "three streams one after another (like pbzip2)");
        // garbage after the last stream is ignored
        ByteArrayOutputStream withJunk = new ByteArrayOutputStream();
        withJunk.write(compress(a, 3));
        byte[] junk = new byte[1000];
        rnd.nextBytes(junk);
        junk[0] = 'X';
        withJunk.write(junk);
        check(same(unpack(withJunk.toByteArray()), a), "garbage after the last stream is ignored");
        ByteArrayOutputStream withZeros = new ByteArrayOutputStream();
        withZeros.write(compress(a, 3));
        withZeros.write(new byte[512]);
        check(same(unpack(withZeros.toByteArray()), a), "zero padding after the stream is ignored");
        // Python's own bz2
        File src = new File(work, "py_in.bin");
        try (FileOutputStream fo = new FileOutputStream(src)) {
            fo.write(text(2000000));
        }
        File pyOut = new File(work, "py_out.bz2");
        for (int lvl : new int[]{1, 5, 9}) {
            TarTests.run("python3", "-c", "import bz2,sys; open(sys.argv[2],'wb').write(bz2.compress(open(sys.argv[1],'rb').read(), int(sys.argv[3])))",
                    src.getPath(), pyOut.getPath(), String.valueOf(lvl));
            check(same(unpack(readFile(pyOut)), text(2000000)), "made by Python bz2, level " + lvl);
        }
        // incremental compressor with flush, one stream
        TarTests.run("python3", "-c", "import bz2,sys\nc=bz2.BZ2Compressor(9)\nd=open(sys.argv[1],'rb').read()\n"
                + "o=b''\nfor i in range(0,len(d),100000): o+=c.compress(d[i:i+100000])\no+=c.flush()\nopen(sys.argv[2],'wb').write(o)",
                src.getPath(), pyOut.getPath());
        check(same(unpack(readFile(pyOut)), text(2000000)), "made by Python's incremental compressor");
        // tar.bz2 end to end
        File tree = TarTests.fresh("bz_tree");
        TarTests.writeRandom(new File(tree, "one.bin"), 100000);
        TarTests.writeRandom(new File(tree, "d/two.bin"), 77777);
        new File(tree, "empty").mkdirs();
        File tb = new File(work, "t.tar.bz2");
        TarTests.run("tar", "-cjf", tb.getPath(), "-C", work.getPath(), "bz_tree");
        File dst = TarTests.fresh("bz_dst");
        TarTests.extract(new BZip2InputStream(new BufferedInputStream(new FileInputStream(tb))), dst);
        check(TarTests.sameTree(tree, new File(dst, "bz_tree")), "a .tar.bz2 made by GNU tar is unpacked correctly (tar + bzip2 together)");
    }

    // ------------------------------------------------------------------ wrong and damaged data

    static boolean failsCleanly(byte[] bz) {
        try {
            unpack(bz);
            return false;
        } catch (IOException e) {
            return true;
        } catch (Throwable t) {
            System.out.println("    wrong kind of error: " + t);
            return false;
        }
    }

    static void testDamage() throws Exception {
        System.out.println("Damage: wrong, cut and changed data");
        check(failsCleanly(new byte[0]), "an empty file");
        check(failsCleanly("hello, this is not bzip2".getBytes("UTF-8")), "text that is not bzip2");
        check(failsCleanly(new byte[]{'B', 'Z', 'h'}), "only the first letters");
        check(failsCleanly(new byte[]{'B', 'Z', 'h', '9'}), "only the header");
        byte[] zip = new byte[100];
        zip[0] = 0x1f;
        zip[1] = (byte) 0x8b;
        check(failsCleanly(zip), "a gzip file");

        byte[] data = text(200000);
        byte[] bz = compress(data, 1);
        // every cut
        int notClean = 0;
        for (int cut = 0; cut < bz.length; cut += Math.max(1, bz.length / 300)) {
            byte[] c = Arrays.copyOf(bz, cut);
            try {
                byte[] out = unpack(c);
                if (cut > 0 && cut < bz.length - 4) {   // a cut file must not look complete
                    notClean++;
                    System.out.println("    cut at " + cut + " gave " + out.length + " bytes without an error");
                }
            } catch (IOException e) {
                // good
            } catch (Throwable t) {
                notClean++;
                System.out.println("    cut at " + cut + ": " + t);
            }
        }
        check(notClean == 0, "cut files always give a clean error");
        // changed bytes
        int bad = 0, passedSame = 0, errors = 0;
        for (int i = 0; i < 5000; i++) {
            byte[] c = bz.clone();
            int changes = 1 + rnd.nextInt(3);
            for (int k = 0; k < changes; k++) c[4 + rnd.nextInt(c.length - 4)] ^= (byte) (1 << rnd.nextInt(8));
            try {
                byte[] out = unpack(c);
                if (same(out, data)) passedSame++;
                else {
                    bad++;
                    if (bad < 4) System.out.println("    changed file gave wrong data without an error");
                }
            } catch (IOException e) {
                errors++;
            } catch (Throwable t) {
                bad++;
                if (bad < 4) System.out.println("    changed file: " + t);
            }
        }
        check(bad == 0, "5000 changed files: only clean errors (" + errors + " errors, " + passedSame + " unchanged results)");
        // damage in the first bytes (the tables)
        int headBad = 0;
        for (int i = 0; i < 3000; i++) {
            byte[] c = bz.clone();
            c[4 + rnd.nextInt(60)] = (byte) rnd.nextInt(256);
            try {
                unpack(c);
            } catch (IOException e) {
                // fine
            } catch (Throwable t) {
                headBad++;
                if (headBad < 4) System.out.println("    changed tables: " + t);
            }
        }
        check(headBad == 0, "3000 files with damaged tables: only clean errors");
    }

    // ------------------------------------------------------------------ speed and memory

    static void testSpeed() throws Exception {
        System.out.println("Speed and memory (limit 128 MB)");
        File big = new File(work, "speed.bin");
        try (OutputStream o = new BufferedOutputStream(new FileOutputStream(big))) {
            byte[] t = text(1 << 20);
            for (int i = 0; i < 60; i++) o.write(t);
        }
        File bz = new File(work, "speed.bz2");
        TarTests.run("sh", "-c", "bzip2 -9 -c '" + big.getPath() + "' > '" + bz.getPath() + "'");
        long t0 = System.currentTimeMillis();
        BZip2InputStream in = new BZip2InputStream(new BufferedInputStream(new FileInputStream(bz)));
        long total = 0;
        byte[] b = new byte[1 << 16];
        int n;
        while ((n = in.read(b)) > 0) total += n;
        in.close();
        double sec = (System.currentTimeMillis() - t0) / 1000.0;
        System.out.println("    60 MB of text unpacked in " + sec + " s (" + (long) (total / 1048576 / Math.max(sec, 0.001)) + " MB/s)");
        check(total == 60L << 20, "all 60 MB came out");
        check(total / 1048576 / Math.max(sec, 0.001) > 5, "faster than 5 MB per second");
        File zeros = new File(work, "zeros.bin");
        try (OutputStream o = new BufferedOutputStream(new FileOutputStream(zeros))) {
            byte[] z = new byte[1 << 20];
            for (int i = 0; i < 200; i++) o.write(z);
        }
        File zbz = new File(work, "zeros.bz2");
        TarTests.run("sh", "-c", "bzip2 -9 -c '" + zeros.getPath() + "' > '" + zbz.getPath() + "'");
        in = new BZip2InputStream(new FileInputStream(zbz));
        total = 0;
        while ((n = in.read(b)) > 0) total += n;
        in.close();
        check(total == 200L << 20, "200 MB of zeros (a 'bomb' of 600 bytes) came out in pieces: " + total);
        check(Runtime.getRuntime().maxMemory() < 200L * 1024 * 1024, "the test ran with a small memory limit");
    }

    public static void main(String[] args) throws Exception {
        work = new File(args.length > 0 ? args[0] : "/tmp/fmarchive_bz_tests");
        TarTests.work = work;
        TarTests.deleteAll(work);
        work.mkdirs();
        long t0 = System.currentTimeMillis();
        testData();
        testStreams();
        testDamage();
        testSpeed();
        System.out.println();
        System.out.println(checks + " checks, " + failures + " failures, " + (System.currentTimeMillis() - t0) / 1000 + " s");
        TarTests.deleteAll(work);
        System.exit(failures == 0 ? 0 : 1);
    }
}
