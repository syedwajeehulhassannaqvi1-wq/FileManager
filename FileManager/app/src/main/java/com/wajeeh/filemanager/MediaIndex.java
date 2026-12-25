package com.wajeeh.filemanager;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Audio, Video, Images, Documents and Reading Files: the list is read straight from Android's
 * own file database (MediaStore). Nothing is searched or scanned here: no folder is walked and
 * no file is opened. One database query returns the files, which are then grouped by folder.
 * Phone memory and the memory card (SD card) are both included.
 */
final class MediaIndex {

    private MediaIndex() {
    }

    /** Every section uses the database list; no section searches folders any more. */
    static boolean usesMediaStore(String type) {
        return true;
    }

    /** Returns folder path -> files of that folder, folders sorted by path. Call off the UI thread. */
    static Map<String, List<File>> load(Context c, String type, boolean hiddenOn) {
        Map<String, List<File>> out = new TreeMap<String, List<File>>();
        Cursor cur = null;
        try {
            ContentResolver cr = c.getContentResolver();
            cur = cr.query(baseUri(type), new String[]{MediaStore.MediaColumns.DATA}, null, null, null);
            if (cur == null) return out;
            int iData = cur.getColumnIndexOrThrow(MediaStore.MediaColumns.DATA);
            String internal = Util.internalRoot().getAbsolutePath();
            File sd = Util.sdCardRoot(c);
            String sdPath = sd == null ? null : sd.getAbsolutePath();
            boolean loose = type.equals("images") || type.equals("reading");
            while (cur.moveToNext()) {
                add(out, cur.getString(iData), type, hiddenOn, loose, internal, sdPath);
            }
        } catch (Throwable t) {
            Logger.log("Media list error (" + type + ")", t);
        } finally {
            if (cur != null) {
                try {
                    cur.close();
                } catch (Throwable ignored) {
                }
            }
        }
        return out;
    }

    private static boolean belongs(File f, String type) {
        if (type.equals("audio")) return Util.isAudio(f);
        if (type.equals("video")) return Util.isVideo(f);
        if (type.equals("images")) return Util.isImage(f);
        return true;   // Documents and Reading Files are filtered in add()
    }

    /**
     * Android's database leaves out most hidden files, so when "Show Hidden Files" is ticked for a whole
     * section they are looked for in the storage itself. Call off the UI thread.
     */
    static void addHidden(Context c, String type, Map<String, List<File>> out) {
        String internal = Util.internalRoot().getAbsolutePath();
        File sd = Util.sdCardRoot(c);
        String sdPath = sd == null ? null : sd.getAbsolutePath();
        walk(Util.internalRoot(), false, 0, out, type, internal, sdPath);
        if (sd != null) walk(sd, false, 0, out, type, internal, sdPath);
    }

    private static void walk(File dir, boolean inHidden, int depth, Map<String, List<File>> out, String type,
                             String internal, String sdPath) {
        if (depth > 30) return;
        File[] kids = dir.listFiles();
        if (kids == null) return;
        boolean loose = type.equals("images") || type.equals("reading");
        for (File k : kids) {
            String n = k.getName();
            boolean hidden = inHidden || n.startsWith(".");
            if (k.isDirectory()) {
                if (n.equals(Util.TRASH_NAME) || Util.isSymlink(k)) continue;
                walk(k, hidden, depth + 1, out, type, internal, sdPath);
            } else if (hidden && belongs(k, type)) {
                String parent = dir.getAbsolutePath();
                String key = loose && (parent.equals(internal) || parent.equals(sdPath)) ? "" : parent;
                List<File> have = out.get(key);
                if (have == null || !have.contains(k)) {
                    add(out, k.getAbsolutePath(), type, true, loose, internal, sdPath);
                }
            }
        }
    }

    /** The hidden files lying directly in one folder, for "Show Hidden Files" inside that folder. */
    static List<File> hiddenIn(File dir, String type) {
        Map<String, List<File>> found = new TreeMap<String, List<File>>();
        File[] kids = dir.listFiles();
        List<File> out = new ArrayList<File>();
        if (kids == null) return out;
        for (File k : kids) {
            if (k.getName().startsWith(".") && k.isFile() && belongs(k, type)) {
                add(found, k.getAbsolutePath(), type, true, false, "", null);
            }
        }
        for (List<File> l : found.values()) out.addAll(l);
        return out;
    }

    /** All storage volumes (phone memory and SD card) on Android 10+, the main one before that. */
    private static Uri baseUri(String type) {
        boolean q = Build.VERSION.SDK_INT >= 29;
        if (type.equals("audio")) {
            return q ? MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
                    : MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
        }
        if (type.equals("video")) {
            return q ? MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
                    : MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
        }
        if (type.equals("images")) {
            return q ? MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
                    : MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        }
        // Documents and Reading Files: every kind of file (needs "All files access" to list them)
        return q ? MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
                : MediaStore.Files.getContentUri("external");
    }

    private static boolean hiddenPath(String path) {
        String[] parts = path.split("/");
        for (String s : parts) {
            if (s.length() > 1 && s.startsWith(".")) return true;
        }
        return false;
    }

    /** Puts one database row into its folder group. Rows that are not usable files are dropped. */
    private static void add(Map<String, List<File>> out, String path, String type, boolean hiddenOn,
                            boolean loose, String internal, String sdPath) {
        if (path == null || path.length() == 0) return;
        File f = new File(path);
        File dir = f.getParentFile();
        if (dir == null) return;
        String name = f.getName();
        if (name.startsWith(SectionFolders.MARK)) return;
        // leftovers of Android's own pending / recycle-bin entries are not real files
        if (name.startsWith(".pending-") || name.startsWith(".trashed-")) return;
        String dirPath = dir.getAbsolutePath();
        if (dirPath.contains("/" + Util.TRASH_NAME)) return;            // deleted items live in Trash only
        if (dirPath.contains("/Android/data") || dirPath.contains("/Android/obb")) return;
        if (!hiddenOn && !type.equals("audio") && !type.equals("video") && hiddenPath(path)) return;
        if (type.equals("reading")) {
            if (!Util.isReading(f)) return;
        } else if (type.equals("docs")) {
            if (name.equals(".nomedia") || Util.isAudio(f) || Util.isVideo(f)) return;
        }
        if (!f.isFile()) return; // a folder row, or the file is already gone
        String key = dirPath;
        if (loose && (dirPath.equals(internal) || (sdPath != null && dirPath.equals(sdPath)))) key = "";
        List<File> l = out.get(key);
        if (l == null) {
            l = new ArrayList<File>();
            out.put(key, l);
        }
        l.add(f);
    }
}
