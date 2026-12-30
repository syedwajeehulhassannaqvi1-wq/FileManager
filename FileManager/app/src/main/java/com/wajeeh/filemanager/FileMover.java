package com.wajeeh.filemanager;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

final class FileMover {
    static final int MOVED = 0;
    static final int FAILED = 1;
    static final int ORIGINAL_STAYS = 2;

    static final long SPACE_MARGIN = 1024L * 1024;

    private static final int BUFFER = 256 * 1024;

    static final class Result {
        final int state;
        final String error;
        Result(int state, String error) {
            this.state = state;
            this.error = error;
        }
    }

    private FileMover() {
    }

    static Result move(File src, File dst, Progress progress) {
        try {
            if (!src.exists()) return new Result(FAILED, "The item does not exist any more");
            if (src.isDirectory() && isInside(dst, src)) return new Result(FAILED, "A folder cannot go inside itself");
            File parent = dst.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                return new Result(FAILED, "The destination folder cannot be created");
            }
            if (src.renameTo(dst)) {
                Arrivals.forget(src);
                Arrivals.mark(dst);
                return new Result(MOVED, null);
            }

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
                deleteTree(dst);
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
            dst.setLastModified(src.lastModified());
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
                    fo.getFD().sync();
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

    static boolean deleteTree(File f) {
        if (f.isDirectory() && !isLink(f)) {
            File[] kids = f.listFiles();
            if (kids != null) {
                for (File k : kids) deleteTree(k);
            }
        }
        return f.delete();
    }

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
