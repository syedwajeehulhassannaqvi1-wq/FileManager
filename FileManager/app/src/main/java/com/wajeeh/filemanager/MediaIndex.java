package com.wajeeh.filemanager;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

final class MediaIndex {
    private MediaIndex() {
    }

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
        if (type.equals("packages")) return Util.isPackageFile(f);
        return true;
    }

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

    static void addPackages(Context c, Map<String, List<File>> out, boolean hidden) {
        Set<String> have = new HashSet<String>();
        for (List<File> l : out.values()) for (File f : l) have.add(f.getPath());
        findPackages(Util.internalRoot(), 0, out, have, hidden);
        File sd = Util.sdCardRoot(c);
        if (sd != null) findPackages(sd, 0, out, have, hidden);
    }

    private static void findPackages(File dir, int depth, Map<String, List<File>> out, Set<String> have,
                                     boolean hidden) {
        if (depth > 30) return;
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File k : kids) {
            String n = k.getName();
            if (!hidden && n.startsWith(".")) continue;
            if (Util.isPackageFile(k) && k.isFile()) {
                if (!have.contains(k.getPath())) {
                    add(out, k.getPath(), "packages", hidden, false, "", null);
                }
            } else if (k.isDirectory()) {
                if (n.equals(Util.TRASH_NAME) || Util.isSymlink(k)) continue;
                String path = k.getPath();
                if (path.endsWith("/Android/data") || path.endsWith("/Android/obb")) continue;
                findPackages(k, depth + 1, out, have, hidden);
            }
        }
    }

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
        return q ? MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
                : MediaStore.Files.getContentUri("external");
    }

    private static void add(Map<String, List<File>> out, String path, String type, boolean hiddenOn,
                            boolean loose, String internal, String sdPath) {
        if (path == null || path.length() == 0) return;
        File f = new File(path);
        File dir = f.getParentFile();
        if (dir == null) return;
        String name = f.getName();
        if (name.startsWith(SectionFolders.MARK)) return;
        if (name.startsWith(".pending-") || name.startsWith(".trashed-")) return;
        String dirPath = dir.getAbsolutePath();
        if (dirPath.contains("/" + Util.TRASH_NAME)) return;
        if (dirPath.contains("/Android/data") || dirPath.contains("/Android/obb")) return;
        if (!hiddenOn && Util.isHiddenPath(path)) return;
        if (type.equals("reading")) {
            if (!Util.isReading(f)) return;
        } else if (type.equals("packages")) {
            if (!Util.isPackageFile(f)) return;
        } else if (type.equals("docs")) {
            if (Util.isPackageFile(f)) return;
            if (name.equals(".nomedia") || Util.isAudio(f) || Util.isVideo(f)) return;
        }
        if (!f.isFile()) return;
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
