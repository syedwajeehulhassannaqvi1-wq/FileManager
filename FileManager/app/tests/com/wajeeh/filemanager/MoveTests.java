package com.wajeeh.filemanager;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

/** Real tests of Copy / Move (FileMover) and of the type for Share (ShareMime). Run: sh run_tests.sh */
public class MoveTests {

    static int passed = 0, failed = 0, skipped = 0;
    static File A;   // one file system
    static File B;   // another file system (so that rename fails and a real copy + delete is needed)

    static void check(boolean ok, String what) {
        if (ok) passed++;
        else {
            failed++;
            System.out.println("  FAIL: " + what);
        }
    }

    static void skip(String what) {
        skipped++;
        System.out.println("  SKIPPED: " + what);
    }

    static void test(String name, Runnable r) {
        System.out.println("- " + name);
        try {
            r.run();
        } catch (Throwable t) {
            failed++;
            System.out.println("  FAIL (exception): " + t);
            t.printStackTrace(System.out);
        }
    }

    // ---------------------------------------------------------------- helpers

    static File mk(File dir, String name) {
        File f = new File(dir, name);
        f.mkdirs();
        return f;
    }

    static void write(File f, byte[] data) throws IOException {
        f.getParentFile().mkdirs();
        FileOutputStream o = new FileOutputStream(f);
        try {
            o.write(data);
        } finally {
            o.close();
        }
    }

    static byte[] random(int n, long seed) {
        byte[] b = new byte[n];
        new Random(seed).nextBytes(b);
        return b;
    }

    static String sha(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        InputStream in = new FileInputStream(f);
        try {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) != -1) md.update(buf, 0, n);
        } finally {
            in.close();
        }
        StringBuilder sb = new StringBuilder();
        for (byte x : md.digest()) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    /** name -> hash of every file below root, and every folder, as a sorted list of lines. */
    static List<String> fingerprint(File root) throws Exception {
        List<String> out = new ArrayList<String>();
        walk(root, root, out);
        java.util.Collections.sort(out);
        return out;
    }

    static void walk(File root, File f, List<String> out) throws Exception {
        String rel = f.getPath().substring(root.getPath().length());
        if (f.isDirectory()) {
            out.add("D " + rel + " mtime=" + f.lastModified() / 1000);
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) walk(root, k, out);
        } else {
            out.add("F " + rel + " " + f.length() + " " + sha(f) + " mtime=" + f.lastModified() / 1000);
        }
    }

    static File tree(File where, int files, int dirs) throws Exception {
        File root = mk(where, "tree");
        Random r = new Random(7);
        for (int d = 0; d < dirs; d++) {
            File dir = mk(root, "dir" + d + "/sub" + (d % 3));
            for (int i = 0; i < files / dirs; i++) {
                write(new File(dir, "file" + i + ".bin"), random(r.nextInt(5000), d * 1000 + i));
            }
        }
        write(new File(root, "empty.txt"), new byte[0]);
        mk(root, "emptyfolder");
        write(new File(root, "\u0627\u0631\u062F\u0648 \u0646\u0627\u0645 (1).txt"), random(100, 5));   // Urdu name
        // old modification times, so that "kept" can be seen
        for (File f : all(root)) f.setLastModified(1500000000000L + f.getName().hashCode() % 100000 * 1000L);
        return root;
    }

    static List<File> all(File root) {
        List<File> l = new ArrayList<File>();
        File[] kids = root.listFiles();
        if (kids != null) for (File k : kids) {
            l.addAll(all(k));
            l.add(k);
        }
        return l;
    }

    static File fresh(File base, String name) {
        File d = new File(base, name);
        FileMover.deleteTree(d);
        d.mkdirs();
        return d;
    }

    // ---------------------------------------------------------------- tests

    static void arrivals() throws Exception {
        java.io.File rec = java.io.File.createTempFile("arr", ".txt");
        java.io.File dir = java.nio.file.Files.createTempDirectory("arrdir").toFile();
        Arrivals.init(rec);
        java.io.File a = new java.io.File(dir, "a"), dst = new java.io.File(dir, "sub/a");
        a.createNewFile();
        a.setLastModified(1000000000L);
        FileMover.move(a, dst, null);
        Arrivals.init(rec);   // as after an app restart
        boolean ok = Arrivals.time(dst) > 0 && Arrivals.time(a) == 0 && dst.lastModified() == 1000000000L;
        Arrivals.unpin(dst.getParentFile());
        ok &= Arrivals.time(dst) == 0;
        FileMover.deleteTree(dir);
        rec.delete();
        if (!ok) throw new AssertionError("arrival record");
        System.out.println("Arrival record: OK");
    }

    public static void main(String[] args) throws Exception {
        arrivals();
        A = fresh(new File(System.getProperty("java.io.tmpdir")), "fm_test_A");
        File shm = new File("/dev/shm");
        if (shm.isDirectory() && shm.canWrite()) B = fresh(shm, "fm_test_B");
        System.out.println("Folder A: " + A + "   Folder B (other file system): " + B);

        test("Move on the same storage is a rename: instant, exact, original gone", new Runnable() {
            public void run() {
                try {
                    File src = tree(fresh(A, "m1"), 40, 4);
                    List<String> before = fingerprint(src);
                    File dst = new File(fresh(A, "m1dst"), "tree");
                    FileMover.Result r = FileMover.move(src, dst, null);
                    check(r.state == FileMover.MOVED, "state MOVED, got " + r.state + " " + r.error);
                    check(!src.exists(), "original is gone");
                    check(fingerprint(dst).equals(before.size() == 0 ? before : renamed(before, src, dst)), "content identical");
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }
        });

        if (B == null) {
            skip("no second file system (/dev/shm): the cross-storage tests were not run");
        } else {
            test("Move to ANOTHER storage: copy + verify + delete; every byte, name, date kept", new Runnable() {
                public void run() {
                    try {
                        File src = tree(fresh(A, "x1"), 400, 8);
                        List<String> before = fingerprint(src);
                        File dst = new File(fresh(B, "x1dst"), "tree");
                        FileMover.Result r = FileMover.move(src, dst, null);
                        check(r.state == FileMover.MOVED, "state MOVED, got " + r.state + " " + r.error);
                        check(!src.exists(), "original is gone after the move");
                        List<String> after = fingerprint(dst);
                        check(after.equals(renamed(before, src, dst)), "names, bytes (SHA-256), folders and dates are identical ("
                                + before.size() + " entries)");
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                }
            });

            test("Move of one big file (300 MB) to another storage", new Runnable() {
                public void run() {
                    try {
                        File big = new File(fresh(A, "x2"), "big.bin");
                        FileOutputStream o = new FileOutputStream(big);
                        byte[] chunk = random(1024 * 1024, 99);
                        for (int i = 0; i < 300; i++) {
                            chunk[0] = (byte) i;
                            o.write(chunk);
                        }
                        o.close();
                        big.setLastModified(1600000000000L);
                        String h = sha(big);
                        File dst = new File(fresh(B, "x2dst"), "big.bin");
                        if (dst.getParentFile().getUsableSpace() < 400L * 1024 * 1024) {
                            skip("not enough space on the second file system for 300 MB");
                            return;
                        }
                        long t0 = System.currentTimeMillis();
                        FileMover.Result r = FileMover.move(big, dst, null);
                        long ms = System.currentTimeMillis() - t0;
                        check(r.state == FileMover.MOVED, "state MOVED, got " + r.state + " " + r.error);
                        check(!big.exists(), "original is gone");
                        check(dst.length() == 300L * 1024 * 1024, "size is exact");
                        check(sha(dst).equals(h), "SHA-256 identical");
                        check(dst.lastModified() / 1000 == 1600000000L, "modification date kept");
                        System.out.println("  (300 MB moved in " + ms + " ms)");
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                }
            });

            test("REGRESSION: a folder nested deeper than the limit must NOT lose its deep files", new Runnable() {
                public void run() {
                    try {
                        File root = mk(fresh(A, "x3"), "deep");
                        File cur = root;
                        for (int i = 0; i < 70; i++) cur = mk(cur, "d" + i);
                        write(new File(cur, "very_deep_file.txt"), random(1000, 3));
                        write(new File(root, "top.txt"), random(10, 4));
                        File dst = new File(fresh(B, "x3dst"), "deep");
                        FileMover.Result r = FileMover.move(root, dst, null);
                        check(r.state == FileMover.FAILED, "move is refused (FAILED), got " + r.state);
                        check(new File(cur, "very_deep_file.txt").exists(), "the deep file is still in the original");
                        check(new File(root, "top.txt").exists(), "the original is untouched");
                        check(!dst.exists(), "no half copy was left at the destination");
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                }
            });

            test("Move over an existing destination on another storage never deletes it", new Runnable() {
                public void run() {
                    try {
                        File src = new File(fresh(A, "x4"), "f.txt");
                        write(src, random(500, 1));
                        File dst = new File(fresh(B, "x4dst"), "f.txt");
                        write(dst, random(500, 2));
                        String keep = sha(dst);
                        FileMover.Result r = FileMover.move(src, dst, null);
                        check(r.state == FileMover.FAILED, "FAILED, got " + r.state);
                        check(src.exists(), "original kept");
                        check(dst.exists() && sha(dst).equals(keep), "the existing destination file is untouched");
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                }
            });

            test("Several items moved one after another: progress only goes up and ends at the total", new Runnable() {
                public void run() {
                    try {
                        final List<Integer> seen = new ArrayList<Integer>();
                        Progress p = new Progress(new Progress.Listener() {
                            public void changed(int percent, String item) {
                                seen.add(percent);
                            }
                            public void hold(boolean on) {
                            }
                        });
                        File s1 = tree(fresh(A, "x5"), 100, 4);
                        File s2 = new File(A, "x5/two.bin");
                        write(s2, random(3 * 1024 * 1024, 8));
                        File dstDir = fresh(B, "x5dst");
                        p.setTotal(Progress.sizeOf(s1) + Progress.sizeOf(s2));
                        check(FileMover.move(s1, new File(dstDir, "tree"), p).state == FileMover.MOVED, "first moved");
                        check(FileMover.move(s2, new File(dstDir, "two.bin"), p).state == FileMover.MOVED, "second moved");
                        p.finish();
                        boolean up = true;
                        for (int i = 1; i < seen.size(); i++) if (seen.get(i) < seen.get(i - 1)) up = false;
                        check(up, "percentage never goes back");
                        check(seen.get(seen.size() - 1) == 100, "last value is 100");
                        check(p.isFinished(), "finished");
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                }
            });
        }

        test("Copy keeps every byte and the dates; a folder cannot go inside itself", new Runnable() {
            public void run() {
                try {
                    File src = tree(fresh(A, "c1"), 100, 5);
                    List<String> before = fingerprint(src);
                    File dst = new File(fresh(A, "c1dst"), "tree");
                    FileMover.copyTree(src, dst, null);
                    check(fingerprint(dst).equals(renamed(before, src, dst)), "copy identical, with dates");
                    check(src.exists(), "original untouched");
                    FileMover.Result r = FileMover.move(src, new File(src, "inside/tree"), null);
                    check(r.state != FileMover.MOVED, "moving a folder into itself does not succeed");
                    check(src.exists() && fingerprint(src).equals(before), "nothing was lost by that attempt");
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }
        });

        test("Copy of a too deeply nested folder fails instead of copying only a part", new Runnable() {
            public void run() {
                try {
                    File root = mk(fresh(A, "c2"), "deep");
                    File cur = root;
                    for (int i = 0; i < 70; i++) cur = mk(cur, "d" + i);
                    write(new File(cur, "x.txt"), random(10, 1));
                    boolean threw = false;
                    try {
                        FileMover.copyTree(root, new File(fresh(A, "c2dst"), "deep"), null);
                    } catch (IOException e) {
                        threw = true;
                    }
                    check(threw, "IOException is thrown");
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }
        });

        test("Unreadable folder: copy / move fail, nothing is deleted", new Runnable() {
            public void run() {
                try {
                    if (isRoot()) {
                        skip("running as root: permissions cannot be taken away, so this case cannot be tested here");
                        return;
                    }
                    File root = mk(fresh(A, "u1"), "t");
                    File locked = mk(root, "locked");
                    write(new File(locked, "secret.txt"), random(50, 1));
                    locked.setReadable(false);
                    locked.setExecutable(false);
                    boolean threw = false;
                    try {
                        FileMover.copyTree(root, new File(fresh(A, "u1dst"), "t"), null);
                    } catch (IOException e) {
                        threw = true;
                    }
                    locked.setReadable(true);
                    locked.setExecutable(true);
                    check(threw, "copy of an unreadable folder fails");
                    check(new File(locked, "secret.txt").exists(), "the file is still there");
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }
        });

        test("Original that cannot be removed: result says ORIGINAL_STAYS, copy is complete", new Runnable() {
            public void run() {
                try {
                    if (isRoot() || B == null) {
                        skip(B == null ? "no second file system" : "running as root: cannot make a folder undeletable here");
                        return;
                    }
                    File holder = mk(fresh(A, "k1"), "holder");
                    File src = mk(holder, "tree");
                    write(new File(src, "a.txt"), random(100, 1));
                    holder.setWritable(false);   // files inside "holder" cannot be deleted or renamed
                    File dst = new File(fresh(B, "k1dst"), "tree");
                    FileMover.Result r = FileMover.move(src, dst, null);
                    holder.setWritable(true);
                    check(r.state == FileMover.ORIGINAL_STAYS, "ORIGINAL_STAYS, got " + r.state + " " + r.error);
                    check(new File(dst, "a.txt").exists() && new File(dst, "a.txt").length() == 100, "complete copy is kept");
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }
        });

        test("Shortcut (symbolic link) is removed, never followed, when deleting", new Runnable() {
            public void run() {
                try {
                    File base = fresh(A, "l1");
                    File real = mk(base, "real");
                    write(new File(real, "keep.txt"), random(10, 1));
                    File link = new File(base, "link");
                    try {
                        java.lang.reflect.Method toPath = File.class.getMethod("toPath");
                        Object lp = toPath.invoke(link), rp = toPath.invoke(real);
                        Class<?> files = Class.forName("java.nio.file.Files");
                        Class<?> path = Class.forName("java.nio.file.Path");
                        files.getMethod("createSymbolicLink", path, path, Class.forName("[Ljava.nio.file.attribute.FileAttribute;"))
                                .invoke(null, lp, rp, java.lang.reflect.Array.newInstance(
                                        Class.forName("java.nio.file.attribute.FileAttribute"), 0));
                    } catch (Throwable t) {
                        skip("cannot create a symbolic link here");
                        return;
                    }
                    check(FileMover.isLink(link), "isLink(link)");
                    check(!FileMover.isLink(real), "!isLink(real)");
                    FileMover.deleteTree(link);
                    check(!link.exists() && new File(real, "keep.txt").exists(), "link removed, target content intact");
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }
        });

        test("Share: one type for several files (ShareMime)", new Runnable() {
            public void run() {
                check(ShareMime.common(Arrays.asList("image/jpeg", "image/jpeg")).equals("image/jpeg"), "same type");
                check(ShareMime.common(Arrays.asList("image/jpeg", "image/png")).equals("image/*"), "same kind");
                check(ShareMime.common(Arrays.asList("image/jpeg", "video/mp4")).equals("*/*"), "mixed");
                check(ShareMime.common(Arrays.asList("image/jpeg", "*/*")).equals("*/*"), "unknown type among them");
                check(ShareMime.common(new ArrayList<String>()).equals("*/*"), "empty");
                check(ShareMime.common(Arrays.asList("application/pdf")).equals("application/pdf"), "one file");
            }
        });

        FileMover.deleteTree(A);
        if (B != null) FileMover.deleteTree(B);
        System.out.println();
        System.out.println("passed " + passed + ", failed " + failed + ", skipped " + skipped);
        if (failed > 0) System.exit(1);
    }

    static boolean isRoot() {
        return "root".equals(System.getProperty("user.name"));
    }

    /** The same lines, as they must look below dst instead of below src (the top folder name may differ). */
    static List<String> renamed(List<String> lines, File src, File dst) {
        // all paths in fingerprint() are relative to the folder given, so they already are the same
        return lines;
    }
}
