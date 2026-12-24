package com.wajeeh.fmarchive;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/** Tests of the tar library against the real GNU tar program. Run with run_tests.sh. */
public class TarTests {

    static int checks = 0, failures = 0;
    static File work;
    static final Random rnd = new Random(12345);

    static void check(boolean ok, String what) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("  FAIL: " + what);
        }
    }

    static String run(String... cmd) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        pb.environment().put("LC_ALL", "C.UTF-8");
        Process p = pb.start();
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        InputStream in = p.getInputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        int code = p.waitFor();
        String out = bo.toString("UTF-8");
        if (code != 0) throw new IOException(Arrays.toString(cmd) + " failed (" + code + "): " + out);
        return out;
    }

    static boolean sameTree(File a, File b) {
        try {
            run("diff", "-r", "--no-dereference", a.getPath(), b.getPath());
            return true;
        } catch (Exception e) {
            System.out.println("    " + e.getMessage().split("\n")[0]);
            return false;
        }
    }

    static void deleteAll(File f) {
        File[] k = f.listFiles();
        if (k != null && !java.nio.file.Files.isSymbolicLink(f.toPath())) for (File x : k) deleteAll(x);
        f.delete();
    }

    static File fresh(String name) {
        File d = new File(work, name);
        deleteAll(d);
        d.mkdirs();
        return d;
    }

    static void writeRandom(File f, long size) throws IOException {
        f.getParentFile().mkdirs();
        OutputStream o = new BufferedOutputStream(new FileOutputStream(f));
        byte[] b = new byte[65536];
        long left = size;
        while (left > 0) {
            rnd.nextBytes(b);
            int n = (int) Math.min(b.length, left);
            o.write(b, 0, n);
            left -= n;
        }
        o.close();
    }

    // ------------------------------------------------------------------ writer: our archives, opened by GNU tar

    static File makeSourceTree(String name) throws IOException {
        File root = fresh(name);
        long[] sizes = {0, 1, 511, 512, 513, 1023, 1024, 4096, 100000, 1048576, 5 * 1048576 + 17};
        for (int i = 0; i < sizes.length; i++) writeRandom(new File(root, "file_" + sizes[i] + ".bin"), sizes[i]);
        new File(root, "empty dir").mkdirs();
        new File(root, "a/b/c/d").mkdirs();
        writeRandom(new File(root, "a/b/c/d/deep.txt"), 777);
        // long names
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 9; i++) sb.append("folder_with_a_long_name_").append(i).append("/");
        writeRandom(new File(root, sb + "file_in_long_path.txt"), 300);      // about 230 characters: splits into prefix and name
        StringBuilder sb2 = new StringBuilder();
        for (int i = 0; i < 14; i++) sb2.append("another_really_long_folder_name_").append(i).append("/");
        writeRandom(new File(root, sb2 + "very_deep.txt"), 200);              // over 255: needs a PAX header
        StringBuilder longName = new StringBuilder();
        for (int i = 0; i < 200; i++) longName.append((char) ('a' + i % 26));
        writeRandom(new File(root, longName + ".dat"), 150);                  // one name of 204 letters
        // letters from other languages
        writeRandom(new File(root, "\u0627\u0631\u062f\u0648 \u0641\u0627\u0626\u0644.txt"), 321);
        writeRandom(new File(root, "\u65e5\u672c\u8a9e/\u30d5\u30a1\u30a4\u30eb.txt"), 99);
        writeRandom(new File(root, "emoji_\uD83D\uDE00.txt"), 55);
        writeRandom(new File(root, "name with spaces & #%=symbols'.txt"), 42);
        writeRandom(new File(root, "\u00e9t\u00e9 caf\u00e9.txt"), 10);
        // times
        long[] times = {1700000000123L, 0L, 946684800000L, 1577836800999L};
        String[] names = {"file_1.bin", "file_0.bin", "file_512.bin", "file_513.bin"};
        for (int i = 0; i < names.length; i++) {
            new File(root, "file_" + names[i].replace("file_", "").replace(".bin", "") + ".bin");
        }
        new File(root, "file_1.bin").setLastModified(1700000000123L);
        new File(root, "file_512.bin").setLastModified(946684800000L);
        new File(root, "file_513.bin").setLastModified(1577836800999L);
        return root;
    }

    static void addTree(TarOutputStream tos, File dir, String prefix) throws IOException {
        File[] kids = dir.listFiles();
        Arrays.sort(kids);
        for (File k : kids) {
            String n = prefix + k.getName();
            if (k.isDirectory()) {
                tos.putDirectory(n, k.lastModified(), 0755);
                addTree(tos, k, n + "/");
            } else {
                tos.putFile(n, k.length(), k.lastModified(), 0644);
                InputStream in = new FileInputStream(k);
                byte[] b = new byte[65536];
                int r;
                while ((r = in.read(b)) > 0) tos.write(b, 0, r);
                in.close();
                tos.closeEntry();
            }
        }
    }

    static void testWriter() throws Exception {
        System.out.println("Writer: our tar files opened by GNU tar");
        File src = makeSourceTree("w_src");
        for (int variant = 0; variant < 2; variant++) {
            boolean gz = variant == 1;
            File tar = new File(work, gz ? "w_out.tar.gz" : "w_out.tar");
            OutputStream os = new BufferedOutputStream(new FileOutputStream(tar));
            if (gz) os = new GZIPOutputStream(os);
            TarOutputStream tos = new TarOutputStream(os);
            addTree(tos, src, "w_src/");
            tos.finish();
            tos.close();
            File dst = fresh(gz ? "w_dst_gz" : "w_dst");
            run("tar", gz ? "xzf" : "xf", tar.getPath(), "-C", dst.getPath());
            check(sameTree(src, new File(dst, "w_src")), (gz ? "tar.gz" : "tar") + ": GNU tar unpacks everything the same");
            // listing is clean (no warnings) and shows the unicode names
            String list = run("tar", gz ? "tzf" : "tf", tar.getPath());
            check(list.contains("\u0627\u0631\u062f\u0648 \u0641\u0627\u0626\u0644.txt"), "list shows the Urdu name");
            check(list.contains("emoji_\uD83D\uDE00.txt"), "list shows the emoji name");
            check(!list.toLowerCase().contains("warning") && !list.toLowerCase().contains("error"), "no warnings from tar");
            // modified times
            File f1 = new File(new File(dst, "w_src"), "file_1.bin");
            check(Math.abs(f1.lastModified() - 1700000000123L) <= 1, "time with milliseconds is kept (" + f1.lastModified() + ")");
            File f512 = new File(new File(dst, "w_src"), "file_512.bin");
            check(f512.lastModified() == 946684800000L, "time of year 2000 is kept");
        }
        // a time that does not fit the old header: year 2300, and one before 1970
        File one = new File(work, "time_test.txt");
        writeRandom(one, 10);
        for (long t : new long[]{10445000000000L, -400000000000L, 253402300799000L}) {
            File tar = new File(work, "time.tar");
            TarOutputStream tos = new TarOutputStream(new FileOutputStream(tar));
            tos.putFile("t.txt", 10, t, 0644);
            tos.write(new byte[10]);
            tos.closeEntry();
            tos.close();
            String l = run("tar", "tvf", tar.getPath());
            check(l.contains("t.txt"), "extreme time " + t + " is readable by tar");
            TarInputStream tin = new TarInputStream(new FileInputStream(tar));
            TarEntry e = tin.getNextEntry();
            check(e != null && e.getModifiedMillis() == t, "extreme time " + t + " is read back (" + (e == null ? null : e.getModifiedMillis()) + ")");
            tin.close();
        }
        // our reader reads our writer (round trip) and gives back the same list
        File tar = new File(work, "w_out.tar");
        TarInputStream tin = new TarInputStream(new BufferedInputStream(new FileInputStream(tar)));
        int files = 0, dirs = 0;
        TarEntry e;
        while ((e = tin.getNextEntry()) != null) {
            if (e.isFile()) {
                files++;
                long n = 0;
                byte[] b = new byte[65536];
                int r;
                while ((r = tin.read(b)) > 0) n += r;
                check(n == e.getSize(), "size of " + e.getName() + " is " + e.getSize() + " and " + n + " bytes were read");
            }
            if (e.isDirectory()) dirs++;
        }
        tin.close();
        String count = run("sh", "-c", "tar tf " + tar.getPath() + " | grep -vc '/$'");
        check(files == Integer.parseInt(count.trim()), "round trip: " + files + " files");
        check(dirs > 0, "round trip: folders found");
    }

    // ------------------------------------------------------------------ reader: archives made by GNU tar

    static void extract(InputStream raw, File out) throws IOException {
        TarInputStream tin = new TarInputStream(raw);
        TarEntry e;
        while ((e = tin.getNextEntry()) != null) {
            File f = new File(out, e.getName());
            if (e.isDirectory()) {
                f.mkdirs();
            } else if (e.isFile()) {
                f.getParentFile().mkdirs();
                OutputStream o = new FileOutputStream(f);
                byte[] b = new byte[65536];
                int r;
                while ((r = tin.read(b)) > 0) o.write(b, 0, r);
                o.close();
                if (e.getModifiedMillis() > 0) f.setLastModified(e.getModifiedMillis());
            } else if (e.isSymbolicLink()) {
                f.getParentFile().mkdirs();
                Files.createSymbolicLink(f.toPath(), Paths.get(e.getLinkName()));
            } else if (e.isHardLink()) {
                f.getParentFile().mkdirs();
                Files.createLink(f.toPath(), new File(out, e.getLinkName()).toPath());
            }
        }
        tin.close();
    }

    static void testReader() throws Exception {
        System.out.println("Reader: archives made by GNU tar in every format");
        File src = makeSourceTree("r_src_full");
        // links
        Files.createSymbolicLink(new File(src, "link_to_file").toPath(), Paths.get("file_1.bin"));
        Files.createSymbolicLink(new File(src, "link_to_dir").toPath(), Paths.get("a/b"));
        Files.createLink(new File(src, "hardlink.bin").toPath(), new File(src, "file_4096.bin").toPath());
        String[] formats = {"gnu", "pax", "posix", "ustar", "v7"};
        for (String fmt : formats) {
            File tree = src;
            if (fmt.equals("ustar") || fmt.equals("v7")) {
                // these formats cannot hold long names or other letters: use a simple tree
                tree = fresh("r_src_" + fmt);
                writeRandom(new File(tree, "plain.bin"), 12345);
                writeRandom(new File(tree, "sub/inner.bin"), 513);
                writeRandom(new File(tree, "empty.bin"), 0);
                new File(tree, "emptydir").mkdirs();
                Files.createSymbolicLink(new File(tree, "link").toPath(), Paths.get("plain.bin"));
                Files.createLink(new File(tree, "hard.bin").toPath(), new File(tree, "plain.bin").toPath());
            }
            for (int gz = 0; gz < 2; gz++) {
                File tar = new File(work, "r_" + fmt + (gz == 1 ? ".tar.gz" : ".tar"));
                run("tar", "--format=" + fmt, gz == 1 ? "-czf" : "-cf", tar.getPath(), "-C", tree.getParent(), tree.getName());
                File dst = fresh("r_dst_" + fmt + gz);
                InputStream in = new BufferedInputStream(new FileInputStream(tar));
                if (gz == 1) in = new GZIPInputStream(in);
                extract(in, dst);
                check(sameTree(tree, new File(dst, tree.getName())), "reads " + fmt + (gz == 1 ? " + gzip" : "") + " made by GNU tar");
            }
        }
        // GNU tar adds long-name headers, "x" headers with times, etc: check the entry details
        File tar = new File(work, "r_pax.tar");
        TarInputStream tin = new TarInputStream(new FileInputStream(tar));
        boolean sawLink = false, sawHard = false, sawUrdu = false;
        TarEntry e;
        while ((e = tin.getNextEntry()) != null) {
            if (e.isSymbolicLink() && e.getName().endsWith("link_to_file")) sawLink = "file_1.bin".equals(e.getLinkName());
            if (e.isHardLink()) sawHard = e.getLinkName() != null && (e.getLinkName().endsWith("file_4096.bin") || e.getLinkName().endsWith("hardlink.bin"));
            if (e.getName().contains("\u0627\u0631\u062f\u0648")) sawUrdu = true;
        }
        tin.close();
        check(sawLink, "symbolic link and its target are read");
        check(sawHard, "hard link and its target are read");
        check(sawUrdu, "Urdu file name is read from a pax archive");
        // sparse file made by GNU tar is recognised, not mixed up
        File sp = new File(work, "sparse.bin");
        RandomAccessFile raf = new RandomAccessFile(sp, "rw");
        raf.setLength(50L * 1024 * 1024);
        raf.seek(10 * 1024 * 1024);
        raf.write(new byte[]{1, 2, 3, 4, 5});
        raf.close();
        File star = new File(work, "sparse.tar");
        run("tar", "--sparse", "--format=gnu", "-cf", star.getPath(), "-C", work.getPath(), "sparse.bin");
        tin = new TarInputStream(new FileInputStream(star));
        e = tin.getNextEntry();
        check(e != null && e.isSparse(), "a sparse file is recognised as sparse");
        check(tin.getNextEntry() == null, "the entry after a sparse file is still found correctly (stream stays aligned)");
        tin.close();
    }

    // ------------------------------------------------------------------ a second, independent program: Python tarfile

    static void testPython() throws Exception {
        System.out.println("Interop: Python tarfile (an independent tar program)");
        File src = makeSourceTree("py_src");
        // our archive opened by Python
        File tar = new File(work, "py_ours.tar");
        TarOutputStream tos = new TarOutputStream(new FileOutputStream(tar));
        addTree(tos, src, "py_src/");
        tos.close();
        File dst = fresh("py_dst1");
        run("python3", "-c", "import tarfile,sys; t=tarfile.open(sys.argv[1]); t.extractall(sys.argv[2]); t.close()",
                tar.getPath(), dst.getPath());
        check(sameTree(src, new File(dst, "py_src")), "Python unpacks our tar file the same");
        // Python archives read by us, in the three formats it can write
        String[] fmts = {"GNU_FORMAT", "PAX_FORMAT", "USTAR_FORMAT"};
        for (String fmt : fmts) {
            File tree = src;
            if (fmt.equals("USTAR_FORMAT")) {
                tree = fresh("py_src_ustar");
                writeRandom(new File(tree, "a.bin"), 1000);
                writeRandom(new File(tree, "d/e.bin"), 513);
                new File(tree, "emptydir").mkdirs();
            }
            File pt = new File(work, "py_" + fmt + ".tar");
            run("python3", "-c", "import tarfile,sys; t=tarfile.open(sys.argv[1],'w',format=getattr(tarfile,sys.argv[3])); "
                            + "t.add(sys.argv[2], arcname=sys.argv[4]); t.close()",
                    pt.getPath(), tree.getPath(), fmt, tree.getName());
            File d = fresh("py_dst_" + fmt);
            extract(new BufferedInputStream(new FileInputStream(pt)), d);
            check(sameTree(tree, new File(d, tree.getName())), "we read what Python wrote (" + fmt + ")");
        }
    }

    // ------------------------------------------------------------------ damaged and strange files

    static void drain(TarInputStream t) throws IOException {
        TarEntry e;
        byte[] b = new byte[4096];
        int guard = 0;
        while ((e = t.getNextEntry()) != null) {
            if (++guard > 100000) throw new IllegalStateException("endless loop");
            while (t.read(b) > 0) { }
        }
    }

    static void testRobustness() throws Exception {
        System.out.println("Robustness: damaged, cut and strange files");
        // empty and tiny inputs
        TarInputStream t0 = new TarInputStream(new ByteArrayInputStream(new byte[0]));
        check(t0.getNextEntry() == null, "an empty file has no entries");
        byte[] twoZero = new byte[1024];
        check(new TarInputStream(new ByteArrayInputStream(twoZero)).getNextEntry() == null, "an empty archive has no entries");
        boolean threw = false;
        try {
            drain(new TarInputStream(new ByteArrayInputStream(new byte[100])));
        } catch (IOException ex) {
            threw = true;
        }
        check(threw, "100 bytes of nothing: a clear error");
        // not a tar file at all
        byte[] junk = new byte[1 << 20];
        rnd.nextBytes(junk);
        threw = false;
        try {
            drain(new TarInputStream(new ByteArrayInputStream(junk)));
        } catch (IOException ex) {
            threw = true;
        }
        check(threw, "random data: a clear error");

        // a good archive, cut at many places and changed at many places
        File src = fresh("rb_src");
        writeRandom(new File(src, "one.bin"), 30000);
        writeRandom(new File(src, "two/inner.bin"), 5000);
        writeRandom(new File(src, "three.txt"), 100);
        Files.createSymbolicLink(new File(src, "lnk").toPath(), Paths.get("three.txt"));
        File tar = new File(work, "rb.tar");
        run("tar", "--format=pax", "-cf", tar.getPath(), "-C", work.getPath(), "rb_src");
        byte[] good = Files.readAllBytes(tar.toPath());
        int cutOk = 0, badType = 0;
        for (int cut = 0; cut < good.length; cut += 97) {
            try {
                drain(new TarInputStream(new ByteArrayInputStream(Arrays.copyOf(good, cut))));
                cutOk++;
            } catch (IOException ex) {
                cutOk++;
            } catch (Throwable ex) {
                badType++;
                System.out.println("    cut at " + cut + ": " + ex);
            }
        }
        check(badType == 0, "cut files give only clean errors (" + cutOk + " cuts tried)");
        int fuzzBad = 0;
        for (int i = 0; i < 4000; i++) {
            byte[] c = good.clone();
            int changes = 1 + rnd.nextInt(4);
            for (int k = 0; k < changes; k++) c[rnd.nextInt(Math.min(c.length, 4096))] = (byte) rnd.nextInt(256);
            try {
                drain(new TarInputStream(new ByteArrayInputStream(c)));
            } catch (IOException ex) {
                // fine
            } catch (Throwable ex) {
                fuzzBad++;
                if (fuzzBad < 5) System.out.println("    fuzz: " + ex);
            }
        }
        check(fuzzBad == 0, "4000 files with changed header bytes: only clean errors");

        // an announced size of 100 GB in a tiny file must not allocate memory or hang
        byte[] big = new byte[1024];
        TarOutputStream.class.getName();
        // build a header by hand through the writer: size 100 GB announced, only a few bytes written
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        TarOutputStream w = new TarOutputStream(bo);
        w.putFile("huge.bin", 100L * 1024 * 1024 * 1024, 0, 0644);
        w.write(new byte[100]);
        byte[] hdrs = bo.toByteArray();   // not closed on purpose: no padding, no end
        threw = false;
        try {
            TarInputStream t = new TarInputStream(new ByteArrayInputStream(hdrs));
            t.getNextEntry();
            byte[] b = new byte[4096];
            while (t.read(b) > 0) { }
        } catch (IOException ex) {
            threw = true;
        }
        check(threw, "a file that is shorter than announced: a clear error");

        // names with characters that are not UTF-8: read as Latin-1, no crash
        byte[] h = new byte[512];
        byte[] name = {(byte) 0xE9, 't', (byte) 0xE9, '.', 't', 'x', 't'};
        System.arraycopy(name, 0, h, 0, name.length);
        TarFormat.putOctal(h, 100, 8, 0644);
        TarFormat.putOctal(h, 108, 8, 0);
        TarFormat.putOctal(h, 116, 8, 0);
        TarFormat.putOctal(h, 124, 12, 0);
        TarFormat.putOctal(h, 136, 12, 1700000000L);
        for (int i = 148; i < 156; i++) h[i] = ' ';
        h[156] = '0';
        long sum = 0;
        for (byte x : h) sum += x & 0xFF;
        TarFormat.putOctal(h, 148, 7, sum);
        h[155] = ' ';
        TarInputStream tl = new TarInputStream(new ByteArrayInputStream(h));
        TarEntry le = tl.getNextEntry();
        check(le != null && le.getName().equals("\u00e9t\u00e9.txt"), "an old Latin-1 name is read (" + (le == null ? null : le.getName()) + ")");
    }

    // ------------------------------------------------------------------ numbers

    static void testNumbers() throws Exception {
        System.out.println("Numbers: octal and big numbers");
        byte[] b = new byte[12];
        TarFormat.putOctal(b, 0, 12, 0777L);
        check(TarFormat.parseNumber(b, 0, 12) == 0777L, "octal 0777");
        TarFormat.putOctal(b, 0, 12, TarFormat.MAX_OCTAL_11);
        check(TarFormat.parseNumber(b, 0, 12) == TarFormat.MAX_OCTAL_11, "biggest octal value");
        boolean threw = false;
        try {
            TarFormat.putOctal(b, 0, 12, TarFormat.MAX_OCTAL_11 + 1);
        } catch (IllegalArgumentException e) {
            threw = true;
        }
        check(threw, "a value that does not fit is refused");
        // GNU base-256: 2^40 and 2^62
        byte[] g = new byte[12];
        g[0] = (byte) 0x80;
        long v = 1L << 40;
        for (int i = 11; i >= 4; i--) {
            g[i] = (byte) (v & 0xFF);
            v >>>= 8;
        }
        check(TarFormat.parseNumber(g, 0, 12) == (1L << 40), "base-256 number 2^40");
        byte[] g2 = new byte[12];
        g2[0] = (byte) 0x80;
        long v2 = 1L << 62;
        for (int i = 11; i >= 4; i--) {
            g2[i] = (byte) (v2 & 0xFF);
            v2 >>>= 8;
        }
        check(TarFormat.parseNumber(g2, 0, 12) == (1L << 62), "base-256 number 2^62");
        byte[] neg = new byte[12];
        Arrays.fill(neg, (byte) 0xFF);
        check(TarFormat.parseNumber(neg, 0, 12) == -1L, "base-256 negative number");
        byte[] huge = new byte[12];
        huge[0] = (byte) 0x80;
        huge[1] = 0x7F;
        threw = false;
        try {
            TarFormat.parseNumber(huge, 0, 12);
        } catch (IOException e) {
            threw = true;
        }
        check(threw, "a number that is too big for a long is refused");
        byte[] bad = "12x4    ".getBytes("ISO-8859-1");
        threw = false;
        try {
            TarFormat.parseNumber(bad, 0, 8);
        } catch (IOException e) {
            threw = true;
        }
        check(threw, "letters inside a number are refused");
    }

    // ------------------------------------------------------------------ a file bigger than 8 GB

    static class ZeroInput extends InputStream {
        long left;
        ZeroInput(long n) { left = n; }
        @Override public int read() { return left-- > 0 ? 0 : -1; }
        @Override public int read(byte[] b, int off, int len) {
            if (left <= 0) return -1;
            int n = (int) Math.min(len, left);
            Arrays.fill(b, off, off + n, (byte) 0);
            left -= n;
            return n;
        }
    }

    static class CaptureOutput extends OutputStream {
        final ByteArrayOutputStream head = new ByteArrayOutputStream();
        long total = 0;
        final int keep;
        CaptureOutput(int keep) { this.keep = keep; }
        @Override public void write(int b) { write(new byte[]{(byte) b}, 0, 1); }
        @Override public void write(byte[] b, int off, int len) {
            if (head.size() < keep) head.write(b, off, Math.min(len, keep - head.size()));
            total += len;
        }
    }

    static void testBigSize() throws Exception {
        System.out.println("Big file: more than 8 GB inside a tar");
        long size = 9L * 1024 * 1024 * 1024 + 12345;
        CaptureOutput cap = new CaptureOutput(4096);
        TarOutputStream w = new TarOutputStream(cap);
        w.putFile("big.bin", size, 1700000000000L, 0644);
        byte[] chunk = new byte[1 << 20];
        long left = size;
        while (left > 0) {
            int n = (int) Math.min(chunk.length, left);
            w.write(chunk, 0, n);
            left -= n;
        }
        w.closeEntry();
        w.finish();
        long expected = 512 /*pax header*/ + 512 /*pax data*/ + 512 + ((size + 511) / 512) * 512 + 1024;
        check(cap.total == expected, "the archive of a 9 GB file has the right length (" + cap.total + " / " + expected + ")");
        // read it back: header bytes from the capture, then zeros
        byte[] head = cap.head.toByteArray();
        int headerLen = 512 * 3;
        SequenceInputStream seq = new SequenceInputStream(new ByteArrayInputStream(head, 0, headerLen),
                new ZeroInput(((size + 511) / 512) * 512 + 1024));
        TarInputStream r = new TarInputStream(seq);
        TarEntry e = r.getNextEntry();
        check(e != null && e.getName().equals("big.bin") && e.getSize() == size, "size of a 9 GB file is read from the pax header");
        long got = 0;
        byte[] b = new byte[1 << 16];
        int n;
        while ((n = r.read(b)) > 0) got += n;
        check(got == size, "all bytes of the 9 GB file are read");
        check(r.getNextEntry() == null, "the end of the archive follows");
        // GNU tar reads our 9 GB header too (it only needs the headers: list a truncated sparse copy is not possible, so check the header text)
        String hdr = new String(head, 512, 100, "ISO-8859-1");
        check(hdr.contains("size=" + size), "the pax header contains the size");
    }

    // ------------------------------------------------------------------ memory: a big stream needs little memory

    static void testMemory() throws Exception {
        System.out.println("Memory: 300 MB through the writer and the reader");
        long size = 300L * 1024 * 1024;
        File f = new File(work, "big_stream.tar.gz");
        OutputStream os = new BufferedOutputStream(new FileOutputStream(f));
        GZIPOutputStream gz = new GZIPOutputStream(os, 65536);
        TarOutputStream w = new TarOutputStream(gz);
        w.putFile("stream.bin", size, 1700000000000L, 0644);
        byte[] chunk = new byte[1 << 16];
        Random r = new Random(1);
        long left = size;
        while (left > 0) {
            for (int i = 0; i < chunk.length; i += 4096) chunk[i] = (byte) r.nextInt();
            int n = (int) Math.min(chunk.length, left);
            w.write(chunk, 0, n);
            left -= n;
        }
        w.closeEntry();
        w.close();
        TarInputStream t = new TarInputStream(new GZIPInputStream(new BufferedInputStream(new FileInputStream(f)), 65536));
        TarEntry e = t.getNextEntry();
        long got = 0;
        byte[] b = new byte[1 << 16];
        int n;
        while ((n = t.read(b)) > 0) got += n;
        check(e != null && got == size, "300 MB read back (" + got + ")");
        check(Runtime.getRuntime().maxMemory() < 200L * 1024 * 1024, "the test ran with a small memory limit");
        t.close();
        f.delete();
    }

    public static void main(String[] args) throws Exception {
        work = new File(args.length > 0 ? args[0] : "/tmp/fmarchive_tests");
        deleteAll(work);
        work.mkdirs();
        long t0 = System.currentTimeMillis();
        testNumbers();
        testWriter();
        testReader();
        testPython();
        testRobustness();
        testBigSize();
        testMemory();
        System.out.println();
        System.out.println(checks + " checks, " + failures + " failures, " + (System.currentTimeMillis() - t0) / 1000 + " s");
        deleteAll(work);
        System.exit(failures == 0 ? 0 : 1);
    }
}
