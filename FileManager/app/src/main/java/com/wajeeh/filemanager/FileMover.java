package com.wajeeh.filemanager;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Copy and Move of files and folders, written so that nothing is ever lost.
 *
 * - A copy that cannot be complete (folder nested too deeply, a folder that cannot be read, no space,
 *   a write error) FAILS and is removed again. It never ends "successfully" with missing files.
 * - A move that has to copy (other storage) deletes the original only after the copy was measured and
 *   matches the original exactly (number of files, number of folders, number of bytes).
 * - If the original cannot be removed afterwards, the result says so (ORIGINAL_STAYS): the complete
 *   copy is kept, nothing is lost, and the caller can tell the person the truth.
 * - Modification times are kept (files and folders).
 * - An existing destination is never deleted by a failed move.
 *
 * No Android classes are used here, so it is tested on a computer (app/tests, run_tests.sh).
 */
final class FileMover {

    static final int MOVED = 0;            // the item is at the new place and gone from the old one
    static final int FAILED = 1;           // nothing changed (original untouched, no half copy left)
    static final int ORIGINAL_STAYS = 2;   // complete copy at the new place, original could not be removed

    /** Free space that must remain after copying to another storage. */
    static final long SPACE_MARGIN = 1024L * 1024;

    private static final int BUFFER = 256 * 1024;

    static final class Result {
        final int state;
        final String error;   // short reason for the person, or null
        Result(int state, String error) {
            this.state = state;
            this.error = error;
        }
    }

    private FileMover() {
    }

    // ------------------------------------------------------------------ move

    /** Moves src to dst (dst is the new full path, not a folder). progress may be null. */
    static Result move(File src, File dst, Progress progress) {
        try {
            if (!src.exists()) return new Result(FAILED, "The item does not exist any more");
            // checked first: a refused move must not even create a folder inside the original
            if (src.isDirectory() && isInside(dst, src)) return new Result(FAILED, "A folder cannot go inside itself");
            File parent = dst.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                return new Result(FAILED, "The destination folder cannot be created");
            }
            if (src.renameTo(dst)) {   // same storage: instant, nothing is copied
                Arrivals.forget(src);
                Arrivals.mark(dst);
                return new Result(MOVED, null);
            }

            // Rename did not work (other storage, or protected). From here on a copy is needed.
            if (dst.exists()) return new Result(FAILED, "An item with this name already exists in the destination");

            long need = Progress.sizeOf(src);
            long free = parent == null ? 0 : parent.getUsableSpace();
            if (free > 0 && free < need + SPACE_MARGIN) {
                return new Result(FAILED, "There is not enough free space in the destination");
            }

            long[] before = measure(src);
            try {
                copyTree(src, dst, progress);
            } catch (IOException e) {
                deleteTree(dst);
                return new Result(FAILED, reason(e));
            }
            long[] after = measure(dst);
            if (before[0] != after[0] || before[1] != after[1] || before[2] != after[2]) {
                deleteTree(dst);   // the copy is not identical (the original changed while copying?): keep the original
                return new Result(FAILED, "The copy did not match the original, so the original was kept");
            }

            Arrivals.mark(dst);
            deleteTree(src);
            if (src.exists()) {
                return new Result(ORIGINAL_STAYS, "Copied, but the original could not be removed (protected or in use)");
            }
            Arrivals.forget(src);
            return new Result(MOVED, null);
        } catch (Throwable t) {
            return new Result(FAILED, reason(t));
        }
    }

    private static String reason(Throwable t) {
        String m = t.getMessage();
        return m == null || m.length() == 0 ? t.getClass().getSimpleName() : m;
    }

    // ------------------------------------------------------------------ copy

    /**
     * Copies a file or a whole folder tree. Throws IOException when it cannot be complete; the caller
     * removes what was made. progress (may be null) is told about every chunk really written, in the
     * same units as Progress.sizeOf: bytes + 1 per file and per folder.
     */
    static void copyTree(File src, File dst, Progress p) throws IOException {
        copy(src, dst, p, 0);
    }

    private static void copy(File src, File dst, Progress p, int depth) throws IOException {
        if (src.isDirectory()) {
            if (depth >= Progress.maxDepth()) {
                throw new IOException("The folder \"" + src.getName() + "\" is nested too deeply");
            }
            if (!dst.isDirectory() && !dst.mkdirs()) throw new IOException("Cannot create the folder \"" + dst.getName() + "\"");
            if (p != null) p.add(1);
            File[] kids = src.listFiles();
            if (kids == null) throw new IOException("Cannot read the folder \"" + src.getName() + "\"");
            for (File k : kids) copy(k, new File(dst, k.getName()), p, depth + 1);
            dst.setLastModified(src.lastModified());   // after the content, which would change it
        } else {
            File parent = dst.getParentFile();
            if (parent != null && !parent.isDirectory()) parent.mkdirs();
            InputStream in = new FileInputStream(src);
            OutputStream out = null;
            boolean ok = false;
            try {
                FileOutputStream fo = new FileOutputStream(dst);
                out = fo;
                byte[] buf = new byte[BUFFER];
                int n;
                while ((n = in.read(buf)) != -1) {
                    fo.write(buf, 0, n);
                    if (p != null) p.add(n);
                }
                fo.flush();
                try {
                    fo.getFD().sync();   // the data is on the storage before the original can be removed
                } catch (Throwable ignored) {
                }
                ok = true;
            } finally {
                try {
                    in.close();
                } catch (IOException ignored) {
                }
                if (out != null) {
                    try {
                        out.close();
                    } catch (IOException e) {
                        if (ok) throw e;
                    }
                }
            }
            dst.setLastModified(src.lastModified());
            if (p != null) p.add(1);
        }
    }

    // ------------------------------------------------------------------ measuring and deleting

    /** {files, folders, bytes} of a file or folder tree, counted exactly as copyTree walks it. */
    static long[] measure(File f) throws IOException {
        long[] r = new long[3];
        walk(f, r, 0);
        return r;
    }

    private static void walk(File f, long[] r, int depth) throws IOException {
        if (f.isDirectory()) {
            if (depth >= Progress.maxDepth()) throw new IOException("The folder \"" + f.getName() + "\" is nested too deeply");
            File[] kids = f.listFiles();
            if (kids == null) throw new IOException("Cannot read the folder \"" + f.getName() + "\"");
            r[1]++;
            for (File k : kids) walk(k, r, depth + 1);
        } else {
            r[0]++;
            r[2] += Math.max(f.length(), 0);
        }
    }

    /** Deletes a file or a folder tree. A shortcut (symbolic link) is removed, never followed. */
    static boolean deleteTree(File f) {
        if (f.isDirectory() && !isLink(f)) {
            File[] kids = f.listFiles();
            if (kids != null) {
                for (File k : kids) deleteTree(k);
            }
        }
        return f.delete();
    }

    /** true if f is a symbolic link (its real path differs from its own path). */
    static boolean isLink(File f) {
        try {
            File parent = f.getParentFile();
            if (parent == null) return false;
            File own = new File(parent.getCanonicalFile(), f.getName());
            return !own.getPath().equals(f.getCanonicalPath());
        } catch (IOException e) {
            return false;
        }
    }

    /** true if inner is the same as outer or lies inside it (by real path). */
    static boolean isInside(File inner, File outer) {
        try {
            String i = inner.getCanonicalPath() + File.separator;
            String o = outer.getCanonicalPath() + File.separator;
            return i.startsWith(o);
        } catch (IOException e) {
            return false;
        }
    }
}
