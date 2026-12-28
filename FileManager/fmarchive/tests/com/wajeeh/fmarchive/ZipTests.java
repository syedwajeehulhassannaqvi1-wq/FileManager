package com.wajeeh.fmarchive;

import java.io.*;
import java.util.*;

/**
 * Tests of our zip reader (ZipCrypto, WinZip AES, plain) and our AES zip writer. Checked against independent
 * programs: Info-ZIP (zip / unzip) for the old password and a separate Python implementation (zipaes_tool.py)
 * for AES, in both directions. Needs: zip, unzip, Python 3 with the 'cryptography' package. Run with run_tests.sh.
 */
public class ZipTests {

    static int checks = 0, failures = 0;
    static File work, here;
    static final Random rnd = new Random(5);

    static void check(boolean ok, String what) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("  FAIL: " + what);
        }
    }

    static byte[] data(int n, boolean compressible) {
        byte[] b = new byte[n];
        if (compressible) for (int i = 0; i < n; i++) b[i] = (byte) ("hello zip world ".charAt(i % 16));
        else rnd.nextBytes(b);
        return b;
    }

    static void write(File f, byte[] b) throws IOException {
        f.getParentFile().mkdirs();
        FileOutputStream o = new FileOutputStream(f);
        o.write(b);
        o.close();
    }

    static byte[] read(File f) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        InputStream in = new FileInputStream(f);
        byte[] b = new byte[65536];
        int n;
        while ((n = in.read(b)) > 0) o.write(b, 0, n);
        in.close();
        return o.toByteArray();
    }

    static byte[] readEntry(ZipReader z, ZipReader.Entry e, String pw) throws IOException {
        InputStream in = z.open(e, pw);
        try {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[65536];
            int n;
            while ((n = in.read(b)) > 0) o.write(b, 0, n);
            return o.toByteArray();
        } finally {
            in.close();
        }
    }

    static String run(File dir, String... cmd) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(cmd);
        if (dir != null) pb.directory(dir);
        pb.redirectErrorStream(true);
        Process p = pb.start();
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        InputStream in = p.getInputStream();
        byte[] b = new byte[8192];
        int n;
        while ((n = in.read(b)) > 0) o.write(b, 0, n);
        int rc = p.waitFor();
        return rc + "\n" + o.toString("UTF-8");
    }

    static boolean ok(String res) {
        return res.startsWith("0\n");
    }

    static void addAll(ZipAesWriter w, File f, String name) throws IOException {
        if (f.isDirectory()) {
            w.addDirectory(name, f.lastModified());
            File[] k = f.listFiles();
            Arrays.sort(k);
            for (File c : k) addAll(w, c, name + "/" + c.getName());
        } else {
            InputStream in = new FileInputStream(f);
            try {
                w.addFile(name, f.lastModified(), in);
            } finally {
                in.close();
            }
        }
    }

    static void makeAes(File src, File out, String pw) throws IOException {
        ZipAesWriter w = new ZipAesWriter(out, pw);
        try {
            addAll(w, src, src.getName());
            w.finish();
        } finally {
            w.close();
        }
    }

    // ------------------------------------------------------------------ tests

    static void testRoundTrip() throws Exception {
        System.out.println("round trip: our writer, our reader");
        File src = new File(work, "rt/tree");
        int[] sizes = {0, 1, 15, 16, 17, 4095, 4096, 4097, 65535, 65536, 65537, 300000};
        for (int i = 0; i < sizes.length; i++) {
            write(new File(src, "f" + sizes[i] + ".bin"), data(sizes[i], false));
            write(new File(src, "t" + sizes[i] + ".txt"), data(sizes[i], true));
        }
        write(new File(src, "sub/\u0627\u0631\u062f\u0648 \u0646\u0627\u0645.txt"), data(500, true));
        write(new File(src, "sub/deeper/\u0939\u093f\u0928\u094d\u0926\u0940.txt"), data(900, false));
        write(new File(src, "with space/a b.txt"), data(10, true));
        new File(src, "empty folder").mkdirs();
        write(new File(src, "big.txt"), data(5 * 1024 * 1024, true));
        File zip = new File(work, "rt/out.zip");
        makeAes(src, zip, "p\u00e4ss \u0627\u0631\u062f\u0648 123");
        ZipReader z = new ZipReader(zip);
        check(z.isEncrypted(), "zip reports encrypted");
        Map<String, ZipReader.Entry> map = new HashMap<String, ZipReader.Entry>();
        for (ZipReader.Entry e : z.entries()) map.put(e.name, e);
        int files = 0;
        for (ZipReader.Entry e : z.entries()) {
            if (e.directory) continue;
            files++;
            File orig = new File(src.getParentFile(), e.name);
            check(orig.isFile(), "entry exists in source: " + e.name);
            if (!orig.isFile()) continue;
            byte[] got = readEntry(z, e, "p\u00e4ss \u0627\u0631\u062f\u0648 123");
            check(Arrays.equals(got, read(orig)), "content equal: " + e.name);
            check(Math.abs(e.time - orig.lastModified()) <= 2000, "time kept: " + e.name);
            check(e.size == orig.length(), "size: " + e.name);
        }
        check(files == sizes.length * 2 + 4, "file count " + files);
        check(map.containsKey("tree/empty folder/") && map.get("tree/empty folder/").directory, "empty folder kept");
        check(map.containsKey("tree/sub/\u0627\u0631\u062f\u0648 \u0646\u0627\u0645.txt"), "Urdu name kept");
        check(map.containsKey("tree/sub/deeper/\u0939\u093f\u0928\u094d\u0926\u0940.txt"), "Hindi name kept");

        // passwords
        try {
            z.checkPassword("wrong");
            check(false, "wrong password must fail");
        } catch (ZipPasswordException e) {
            check(e.wrong, "wrong password flagged wrong");
        }
        try {
            z.open(map.get("tree/f1.bin"), null);
            check(false, "missing password must fail");
        } catch (ZipPasswordException e) {
            check(!e.wrong, "missing password flagged missing");
        }
        z.checkPassword("p\u00e4ss \u0627\u0631\u062f\u0648 123");
        check(true, "right password accepted");

        // independent check: Python decrypts what our Java wrote
        File dec = new File(work, "rt/dec");
        String r = run(here, "python3", "zipaes_tool.py", "decrypt", zip.getPath(), "p\u00e4ss \u0627\u0631\u062f\u0648 123", dec.getPath());
        check(ok(r) && r.contains("OK"), "python decrypts our zip: " + r);
        if (ok(r)) {
            for (ZipReader.Entry e : z.entries()) {
                if (e.directory) continue;
                File a = new File(dec, e.name), b = new File(src.getParentFile(), e.name);
                check(a.isFile() && Arrays.equals(read(a), read(b)), "python output equal: " + e.name);
            }
        }
    }

    static void testTamper() throws Exception {
        System.out.println("damaged data");
        File src = new File(work, "tp/x.txt");
        write(src, data(20000, false));
        File zip = new File(work, "tp/x.zip");
        ZipAesWriter w = new ZipAesWriter(zip, "secret");
        InputStream in = new FileInputStream(src);
        w.addFile("x.txt", src.lastModified(), in);
        in.close();
        w.finish();
        w.close();
        byte[] all = read(zip);
        byte[] bad = all.clone();
        bad[30 + 5 + 11 + 16 + 2 + 100] ^= 1;   // inside the encrypted data
        File badf = new File(work, "tp/bad.zip");
        write(badf, bad);
        ZipReader z = new ZipReader(badf);
        try {
            readEntry(z, z.entries().get(0), "secret");
            check(false, "damaged AES data must be detected");
        } catch (ZipPasswordException e) {
            check(false, "damage is not a password problem");
        } catch (IOException e) {
            check(true, "damaged AES data detected");
        }
        byte[] bad2 = all.clone();
        bad2[bad2.length - 22 - 80 - 3] ^= 1;   // inside the authentication code area (before the table)
        // (position found by search: last 10 bytes before the central directory)
        int cd = -1;
        for (int i = all.length - 22; i >= 0; i--) if (all[i] == 0x50 && all[i + 1] == 0x4b && all[i + 2] == 1 && all[i + 3] == 2) { cd = i; break; }
        bad2 = all.clone();
        bad2[cd - 3] ^= 1;
        write(badf, bad2);
        z = new ZipReader(badf);
        try {
            readEntry(z, z.entries().get(0), "secret");
            check(false, "damaged authentication code must be detected");
        } catch (IOException e) {
            check(!(e instanceof ZipPasswordException), "damaged authentication code detected");
        }
        // cut file
        byte[] cut = Arrays.copyOf(all, all.length / 2);
        write(badf, cut);
        try {
            new ZipReader(badf);
            check(false, "cut zip must fail");
        } catch (IOException e) {
            check(true, "cut zip gives IOException");
        }
    }

    static void testInfoZip() throws Exception {
        System.out.println("Info-ZIP old password (ZipCrypto) and plain zips");
        File dir = new File(work, "iz");
        File src = new File(dir, "src");
        write(new File(src, "a.txt"), data(1000, true));
        write(new File(src, "b.bin"), data(70000, false));
        write(new File(src, "sub/c.txt"), data(0, true));
        write(new File(src, "sub/\u0627\u0631\u062f\u0648.txt"), data(333, true));
        String[][] variants = {
                {"-r", "-e", "-P", "pw1"},
                {"-r", "-0", "-e", "-P", "pw2"},
                {"-r", "-e", "-P", "p\u00e4ss"},
        };
        String[] pws = {"pw1", "pw2", "p\u00e4ss"};
        for (int v = 0; v < variants.length; v++) {
            File zip = new File(dir, "v" + v + ".zip");
            zip.delete();
            List<String> cmd = new ArrayList<String>();
            cmd.add("zip");
            cmd.addAll(Arrays.asList(variants[v]));
            cmd.add(zip.getPath());
            cmd.add("src");
            String r = run(dir, cmd.toArray(new String[0]));
            check(ok(r), "zip made " + v + ": " + r);
            ZipReader z = new ZipReader(zip);
            check(z.isEncrypted(), "ZipCrypto zip reported encrypted " + v);
            try {
                z.checkPassword("nope");
                check(false, "wrong ZipCrypto password must fail " + v);
            } catch (ZipPasswordException e) {
                check(e.wrong, "wrong ZipCrypto password flagged " + v);
            }
            z.checkPassword(pws[v]);
            for (ZipReader.Entry e : z.entries()) {
                if (e.directory) continue;
                byte[] got = readEntry(z, e, pws[v]);
                check(Arrays.equals(got, read(new File(dir, e.name))), "ZipCrypto content " + v + " " + e.name);
            }
        }
        // streamed zip: sizes follow the data (data descriptor), check byte comes from the time
        File zs = new File(dir, "stream.zip");
        zs.delete();
        String r = run(dir, "sh", "-c", "cat src/b.bin | zip -e -P streampw stream.zip -");
        check(ok(r), "streamed zip made: " + r);
        ZipReader z = new ZipReader(zs);
        z.checkPassword("streampw");
        check(Arrays.equals(readEntry(z, z.entries().get(0), "streampw"), read(new File(src, "b.bin"))), "streamed ZipCrypto content");
        // plain zip (no password) with our reader
        File pz = new File(dir, "plain.zip");
        pz.delete();
        r = run(dir, "zip", "-r", pz.getPath(), "src");
        check(ok(r), "plain zip made");
        z = new ZipReader(pz);
        check(!z.isEncrypted(), "plain zip not encrypted");
        for (ZipReader.Entry e : z.entries()) {
            if (e.directory) continue;
            check(Arrays.equals(readEntry(z, e, null), read(new File(dir, e.name))), "plain content " + e.name);
        }
    }

    static void testPythonMade() throws Exception {
        System.out.println("zips made by the independent Python tool (AE-1, AE-2, 128/192/256 bit)");
        File dir = new File(work, "py");
        write(new File(dir, "one.txt"), data(1234, true));
        write(new File(dir, "two.bin"), data(100000, false));
        write(new File(dir, "empty.txt"), data(0, true));
        write(new File(dir, "tiny.txt"), data(3, true));
        for (int strength = 1; strength <= 3; strength++) {
            for (int ae = 1; ae <= 2; ae++) {
                File zip = new File(dir, "s" + strength + "ae" + ae + ".zip");
                String r = run(here, "python3", "zipaes_tool.py", "make", zip.getPath(), "pa\u00e9ss", "" + strength, "" + ae,
                        "one.txt=" + new File(dir, "one.txt"), "two.bin=" + new File(dir, "two.bin"),
                        "empty.txt=" + new File(dir, "empty.txt"), "tiny.txt=" + new File(dir, "tiny.txt"));
                check(ok(r), "python made zip s" + strength + " ae" + ae + ": " + r);
                if (!ok(r)) continue;
                ZipReader z = new ZipReader(zip);
                check(z.isEncrypted(), "python zip encrypted");
                try {
                    z.checkPassword("x");
                    check(false, "wrong password on python zip");
                } catch (ZipPasswordException e) {
                    check(e.wrong, "wrong password flagged on python zip");
                }
                for (ZipReader.Entry e : z.entries()) {
                    byte[] got = readEntry(z, e, "pa\u00e9ss");
                    check(Arrays.equals(got, read(new File(dir, e.name))), "python content s" + strength + " ae" + ae + " " + e.name);
                }
            }
        }
    }

    static void testManyEntries() throws Exception {
        System.out.println("many entries (zip64 table of contents)");
        File zip = new File(work, "many.zip");
        ZipAesWriter w = new ZipAesWriter(zip, "pw");
        int n = 70000;
        for (int i = 0; i < n; i++) w.addDirectory("d" + i, 0);
        byte[] one = "last".getBytes("UTF-8");
        w.addFile("last.txt", 0, new ByteArrayInputStream(one));
        w.finish();
        w.close();
        ZipReader z = new ZipReader(zip);
        check(z.entries().size() == n + 1, "entry count " + z.entries().size());
        ZipReader.Entry last = z.entries().get(n);
        check(last.name.equals("last.txt") && Arrays.equals(readEntry(z, last, "pw"), one), "last entry readable");
        String r = run(null, "unzip", "-l", zip.getPath());
        check(r.contains("70001 files") || r.contains("last.txt"), "unzip also lists it: " + r.substring(Math.max(0, r.length() - 80)));
    }

    static void testNotZip() throws Exception {
        System.out.println("bad input");
        File f = new File(work, "junk.zip");
        write(f, data(1000, false));
        try {
            new ZipReader(f);
            check(false, "junk must fail");
        } catch (IOException e) {
            check(true, "junk gives IOException");
        }
        write(f, new byte[0]);
        try {
            new ZipReader(f);
            check(false, "empty file must fail");
        } catch (IOException e) {
            check(true, "empty file gives IOException");
        }
    }

    public static void main(String[] a) throws Exception {
        work = new File(a.length > 0 ? a[0] : "/tmp/fmarchive_zip_tests");
        here = new File(a.length > 1 ? a[1] : "tests").getAbsoluteFile();
        deleteAll(work);
        work.mkdirs();
        testRoundTrip();
        testTamper();
        testInfoZip();
        testPythonMade();
        testManyEntries();
        testNotZip();
        System.out.println(checks + " checks, " + failures + " failures");
        if (failures > 0) System.exit(1);
    }

    static void deleteAll(File f) {
        File[] k = f.listFiles();
        if (k != null) for (File c : k) deleteAll(c);
        f.delete();
    }
}
