package com.wajeeh.filemanager;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;

/**
 * The work of "Delete (move to Trash)", "Restore" and "Delete permanently", without Android classes (tested on a computer).
 *
 * A trashed item lives in  [trash folder]/[id]/[name]  and its old place is written to  [trash folder]/[id].origin.
 * Rules: nothing is ever deleted unless a complete copy exists somewhere else or the person asked for permanent
 * deletion; the origin note is written BEFORE the move and removed only when the item is really gone from Trash.
 */
final class TrashCore {

    private TrashCore() {
    }

    /** true if f is one of the roots (internal storage, memory card) or a folder that contains one: never deleted. */
    static boolean isProtected(File f, List<File> roots) {
        for (File r : roots) {
            if (r != null && FileMover.isInside(r, f)) return true;   // r is f itself or inside f
        }
        return false;
    }

    /** Moves f into the Trash. MOVED / ORIGINAL_STAYS: it is in Trash. FAILED: nothing changed. */
    static FileMover.Result putIn(File trashDir, File f, String id) {
        try {
            if (!f.exists()) return new FileMover.Result(FileMover.FAILED, "The item does not exist any more");
            if (!trashDir.isDirectory() && !trashDir.mkdirs()) {
                return new FileMover.Result(FileMover.FAILED, "The Trash folder cannot be created");
            }
            File nomedia = new File(trashDir, ".nomedia");   // keeps trashed photos and videos out of the gallery
            if (!nomedia.exists()) {
                try {
                    nomedia.createNewFile();
                } catch (IOException ignored) {
                }
            }
            File holder = new File(trashDir, id);
            if (!holder.mkdirs()) return new FileMover.Result(FileMover.FAILED, "The Trash folder cannot be written");
            File originFile = new File(trashDir, id + ".origin");
            writeText(originFile, f.getAbsolutePath());   // before the move: a killed app still knows where it came from
            FileMover.Result r = FileMover.move(f, new File(holder, f.getName()), null);
            if (r.state == FileMover.FAILED) {
                FileMover.deleteTree(holder);   // holds nothing of value: a failed move leaves no copy
                originFile.delete();
            }
            return r;
        } catch (Throwable t) {
            return new FileMover.Result(FileMover.FAILED, t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage());
        }
    }

    /**
     * Puts the item back. Returns the new place, or null if it could not be restored (the item stays in Trash).
     * When the complete copy is back, the Trash entry is removed.
     */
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
        purge(holder, originFile);   // the complete copy is at dest, so nothing is lost here
        return dest;
    }

    /** Deletes the Trash entry for good. The origin note goes only if the entry is really gone. */
    static boolean purge(File holder, File originFile) {
        FileMover.deleteTree(holder);
        if (holder.exists()) return false;
        originFile.delete();
        return true;
    }

    /** true if the path is inside a Trash folder named trashName (a whole path part, not a longer name). */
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
