package com.wajeeh.filemanager;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;

final class TrashCore {
    private TrashCore() {
    }

    static boolean isProtected(File f, List<File> roots) {
        for (File r : roots) {
            if (r != null && FileMover.isInside(r, f)) return true;
        }
        return false;
    }

    static FileMover.Result putIn(File trashDir, File f, String id) {
        try {
            if (!f.exists()) return new FileMover.Result(FileMover.FAILED, "The item does not exist any more");
            if (!trashDir.isDirectory() && !trashDir.mkdirs()) {
                return new FileMover.Result(FileMover.FAILED, "The Trash folder cannot be created");
            }
            File nomedia = new File(trashDir, ".nomedia");
            if (!nomedia.exists()) {
                try {
                    nomedia.createNewFile();
                } catch (IOException ignored) {
                }
            }
            File holder = new File(trashDir, id);
            if (!holder.mkdirs()) return new FileMover.Result(FileMover.FAILED, "The Trash folder cannot be written");
            File originFile = new File(trashDir, id + ".origin");
            writeText(originFile, f.getAbsolutePath());
            FileMover.Result r = FileMover.move(f, new File(holder, f.getName()), null);
            if (r.state == FileMover.FAILED) {
                FileMover.deleteTree(holder);
                originFile.delete();
            }
            return r;
        } catch (Throwable t) {
            return new FileMover.Result(FileMover.FAILED, t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage());
        }
    }

    static File restore(File holder, File item, File originFile, String origin, File fallbackDir) {
        File dest;
        if (origin != null && origin.length() > 0) {
            File o = new File(origin);
            File parent = o.getParentFile();
            dest = o.exists() && parent != null ? uniqueIn(parent, o.getName()) : o;
        } else {
            dest = uniqueIn(fallbackDir, item.getName());
        }
        FileMover.Result r = FileMover.move(item, dest, null);
        if (r.state == FileMover.FAILED) return null;
        purge(holder, originFile);
        return dest;
    }

    static boolean purge(File holder, File originFile) {
        FileMover.deleteTree(holder);
        if (holder.exists()) return false;
        originFile.delete();
        return true;
    }

    static boolean isInTrash(String path, String trashName) {
        return path.contains("/" + trashName + "/") || path.endsWith("/" + trashName);
    }

    static File uniqueIn(File dir, String name) {
        File f = new File(dir, name);
        if (!f.exists()) return f;
        String base = name, ext = "";
        int i = name.lastIndexOf('.');
        if (i > 0) {
            base = name.substring(0, i);
            ext = name.substring(i);
        }
        for (int n = 1; ; n++) {
            f = new File(dir, base + " (" + n + ")" + ext);
            if (!f.exists()) return f;
        }
    }

    static void writeText(File f, String text) throws IOException {
        OutputStream o = new FileOutputStream(f);
        try {
            o.write(text.getBytes("UTF-8"));
        } finally {
            o.close();
        }
    }

    static String readText(File f) {
        try {
            InputStream in = new FileInputStream(f);
            try {
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) != -1) bo.write(buf, 0, n);
                return bo.toString("UTF-8");
            } finally {
                in.close();
            }
        } catch (IOException e) {
            return null;
        }
    }
}
