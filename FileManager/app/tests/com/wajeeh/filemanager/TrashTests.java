package com.wajeeh.filemanager;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;

/** Real tests of Delete (to Trash), Restore and Delete permanently (TrashCore + FileMover). Run: sh run_tests.sh */
public class TrashTests {

    static int passed = 0, failed = 0, skipped = 0;
    static final String NAME = ".FileManagerTrash";

    static void check(boolean ok, String what) {
        if (ok) passed++;
        else {
            failed++;
            System.out.println("  FAIL: " + what);
        }
    }

    interface T { void run() throws Exception; }

    static void test(String name, T t) {
        System.out.println("- " + name);
        try {
            t.run();
        } catch (Throwable e) {
            failed++;
            System.out.println("  FAIL (exception): " + e);
            e.printStackTrace(System.out);
        }
    }

    static void write(File f, int n) throws Exception {
        f.getParentFile().mkdirs();
        FileOutputStream o = new FileOutputStream(f);
        byte[] b = new byte[n];
        new java.util.Random(n).nextBytes(b);
        o.write(b);
        o.close();
    }

    static File fresh(File base, String name) {
        File d = new File(base, name);
        FileMover.deleteTree(d);
        d.mkdirs();
        return d;
    }

    static boolean root() {
        return "root".equals(System.getProperty("user.name"));
    }

    public static void main(String[] a) throws Exception {
        final File base = fresh(new File(System.getProperty("java.io.tmpdir")), "fm_trash_test");
        final File other = new File("/dev/shm").canWrite() ? fresh(new File("/dev/shm"), "fm_trash_test2") : null;

        test("Delete: a file goes to Trash with its old place noted; Restore puts it back exactly", new T() {
            public void run() throws Exception {
                File dir = fresh(base, "t1");
                File f = new File(dir, "\u0627\u0631\u062F\u0648 report.txt");
                write(f, 1234);
                f.setLastModified(1500000000000L);
                File trash = new File(base, "t1trash");
                FileMover.Result r = TrashCore.putIn(trash, f, "100_0");
                check(r.state == FileMover.MOVED, "MOVED");
                check(!f.exists(), "gone from the old place");
                File holder = new File(trash, "100_0");
                File item = new File(holder, f.getName());
                check(item.exists() && item.length() == 1234, "in Trash, same size");
                File originFile = new File(trash, "100_0.origin");
                check(f.getAbsolutePath().equals(TrashCore.readText(originFile)), "old place saved (also with Urdu letters)");
                File back = TrashCore.restore(holder, item, originFile, TrashCore.readText(originFile), new File(base, "Restored"));
                check(f.equals(back) && f.exists() && f.length() == 1234, "restored to the same place");
                check(f.lastModified() / 1000 == 1500000000L, "date kept");
                check(!holder.exists() && !originFile.exists(), "Trash entry removed after restore");
            }
        });

        test("Delete a folder with content, then Restore: nothing missing", new T() {
            public void run() throws Exception {
                File dir = fresh(base, "t2");
                File d = new File(dir, "photos");
                for (int i = 0; i < 50; i++) write(new File(d, "s" + (i % 5) + "/p" + i + ".jpg"), 100 + i);
                new File(d, "empty").mkdirs();
                long[] before = FileMover.measure(d);
                File trash = new File(base, "t2trash");
                check(TrashCore.putIn(trash, d, "1_1").state == FileMover.MOVED, "trashed");
                check(!d.exists(), "gone from the old place");
                File item = new File(new File(trash, "1_1"), "photos");
                long[] inTrash = FileMover.measure(item);
                check(java.util.Arrays.equals(before, inTrash), "all files and folders are in Trash");
                File back = TrashCore.restore(item.getParentFile(), item, new File(trash, "1_1.origin"), d.getAbsolutePath(), base);
                check(back != null && java.util.Arrays.equals(before, FileMover.measure(back)), "all restored");
            }
        });

        test("Restore when the old place is taken: the new name gets a number, the other file is untouched", new T() {
            public void run() throws Exception {
                File dir = fresh(base, "t3");
                File f = new File(dir, "a.txt");
                write(f, 10);
                File trash = new File(base, "t3trash");
                TrashCore.putIn(trash, f, "5_0");
                write(f, 99);   // somebody made a new a.txt meanwhile
                File item = new File(new File(trash, "5_0"), "a.txt");
                File back = TrashCore.restore(item.getParentFile(), item, new File(trash, "5_0.origin"), f.getAbsolutePath(), base);
                check(back != null && back.getName().equals("a (1).txt") && back.length() == 10, "restored as a (1).txt");
                check(f.length() == 99, "the newer a.txt was not replaced");
            }
        });

        test("Restore when the old folder was deleted: it is made again", new T() {
            public void run() throws Exception {
                File dir = fresh(base, "t4");
                File f = new File(dir, "gone/sub/x.txt");
                write(f, 20);
                File trash = new File(base, "t4trash");
                TrashCore.putIn(trash, f, "7_0");
                FileMover.deleteTree(new File(dir, "gone"));
                File item = new File(new File(trash, "7_0"), "x.txt");
                File back = TrashCore.restore(item.getParentFile(), item, new File(trash, "7_0.origin"), f.getAbsolutePath(), base);
                check(f.equals(back) && f.exists(), "restored into the re-created folder");
            }
        });

        test("Two items with the same name do not collide in Trash", new T() {
            public void run() throws Exception {
                File dir = fresh(base, "t5");
                File f1 = new File(dir, "one/same.txt"), f2 = new File(dir, "two/same.txt");
                write(f1, 11);
                write(f2, 22);
                File trash = new File(base, "t5trash");
                check(TrashCore.putIn(trash, f1, "9_0").state == FileMover.MOVED, "first");
                check(TrashCore.putIn(trash, f2, "9_1").state == FileMover.MOVED, "second");
                check(new File(trash, "9_0/same.txt").length() == 11 && new File(trash, "9_1/same.txt").length() == 22, "both kept");
            }
        });

        test("A missing item: nothing is made in Trash", new T() {
            public void run() throws Exception {
                File trash = new File(base, "t6trash");
                FileMover.Result r = TrashCore.putIn(trash, new File(base, "no_such_file"), "1_0");
                check(r.state == FileMover.FAILED, "FAILED");
                check(!new File(trash, "1_0").exists() && !new File(trash, "1_0.origin").exists(), "no empty holder or note left");
            }
        });

        test("Permanent delete removes a whole tree; Trash purge removes entry and note", new T() {
            public void run() throws Exception {
                File dir = fresh(base, "t7");
                File d = new File(dir, "big");
                for (int i = 0; i < 100; i++) write(new File(d, "a" + i % 7 + "/b/f" + i), 50);
                check(FileMover.deleteTree(d) && !d.exists(), "tree deleted completely");
                File f = new File(dir, "x.txt");
                write(f, 5);
                File trash = new File(base, "t7trash");
                TrashCore.putIn(trash, f, "3_0");
                check(TrashCore.purge(new File(trash, "3_0"), new File(trash, "3_0.origin")), "purge reports done");
                check(!new File(trash, "3_0").exists() && !new File(trash, "3_0.origin").exists(), "entry and note are gone");
            }
        });

        test("Purge that cannot finish keeps the note, so Restore still knows the old place", new T() {
            public void run() throws Exception {
                if (root()) {
                    skipped++;
                    System.out.println("  SKIPPED: running as root");
                    return;
                }
                File dir = fresh(base, "t8");
                File f = new File(dir, "x.txt");
                write(f, 5);
                File trash = new File(base, "t8trash");
                TrashCore.putIn(trash, f, "4_0");
                File holder = new File(trash, "4_0");
                holder.setWritable(false);   // its content cannot be deleted
                boolean done = TrashCore.purge(holder, new File(trash, "4_0.origin"));
                holder.setWritable(true);
                check(!done, "purge says it did not finish");
                check(new File(trash, "4_0.origin").exists(), "origin note is kept");
            }
        });

        test("Storages and folders containing them are protected; normal folders are not", new T() {
            public void run() throws Exception {
                File root = fresh(base, "storage");
                File sd = fresh(base, "sdcard");
                List<File> roots = new ArrayList<File>();
                roots.add(root);
                roots.add(sd);
                check(TrashCore.isProtected(root, roots), "internal storage root");
                check(TrashCore.isProtected(sd, roots), "memory card root");
                check(TrashCore.isProtected(base, roots), "a folder that contains a storage");
                check(!TrashCore.isProtected(new File(root, "DCIM"), roots), "DCIM inside storage");
                check(!TrashCore.isProtected(new File(base, "storage2"), roots), "a different folder with a similar name");
            }
        });

        test("isInTrash looks at whole folder names", new T() {
            public void run() {
                check(TrashCore.isInTrash("/storage/emulated/0/.FileManagerTrash/1_0/a.txt", NAME), "inside");
                check(TrashCore.isInTrash("/storage/emulated/0/.FileManagerTrash", NAME), "the Trash folder itself");
                check(!TrashCore.isInTrash("/storage/emulated/0/.FileManagerTrashOld/a.txt", NAME), "a longer name is not Trash");
                check(!TrashCore.isInTrash("/storage/emulated/0/Download/a.txt", NAME), "normal path");
            }
        });

        if (other != null) {
            test("Trash on another storage than the item: complete copy first, then the original goes; Restore back", new T() {
                public void run() throws Exception {
                    File dir = fresh(base, "t9");
                    File d = new File(dir, "docs");
                    for (int i = 0; i < 30; i++) write(new File(d, "k/f" + i), 1000 + i);
                    long[] before = FileMover.measure(d);
                    File trash = new File(other, "t9trash");
                    check(TrashCore.putIn(trash, d, "8_0").state == FileMover.MOVED, "trashed across storages");
                    check(!d.exists(), "original gone");
                    File item = new File(new File(trash, "8_0"), "docs");
                    check(java.util.Arrays.equals(before, FileMover.measure(item)), "complete in Trash");
                    File back = TrashCore.restore(item.getParentFile(), item, new File(trash, "8_0.origin"), d.getAbsolutePath(), base);
                    check(back != null && java.util.Arrays.equals(before, FileMover.measure(back)), "restored completely");
                }
            });
        }

        FileMover.deleteTree(base);
        if (other != null) FileMover.deleteTree(other);
        System.out.println();
        System.out.println("passed " + passed + ", failed " + failed + ", skipped " + skipped);
        if (failed > 0) System.exit(1);
    }
}
