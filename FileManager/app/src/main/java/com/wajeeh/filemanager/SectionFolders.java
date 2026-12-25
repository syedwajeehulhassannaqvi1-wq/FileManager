package com.wajeeh.filemanager;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Folders made from inside a section (Documents, Reading Files ...). A small hidden marker file inside
 * the folder says which section made it, so renaming or moving the folder keeps it. Folders made in
 * Documents are not listed in Internal Storage or SD Card.
 */
final class SectionFolders {

    static final String MARK = ".fmsection_";

    private SectionFolders() {
    }

    static boolean madeIn(File dir, String type) {
        return new File(dir, MARK + type).isFile();
    }

    static boolean documentsOnly(File f) {
        return f.isDirectory() && madeIn(f, "docs");
    }

    static void mark(Context c, File dir, String type) {
        try {
            new File(dir, MARK + type).createNewFile();
        } catch (Exception e) {
            Logger.log("Cannot mark folder " + dir, e);
        }
        SharedPreferences p = c.getSharedPreferences("section_folders", Context.MODE_PRIVATE);
        Set<String> parents = new HashSet<String>(p.getStringSet(type, new HashSet<String>()));
        parents.add(dir.getParent());
        p.edit().putStringSet(type, parents).apply();
    }

    static List<File> children(File dir, String type) {
        List<File> out = new ArrayList<File>();
        File[] kids = dir.listFiles();
        if (kids == null) return out;
        for (File k : kids) if (k.isDirectory() && madeIn(k, type)) out.add(k);
        return out;
    }

    /** The top of Internal Storage or of the SD card. */
    static boolean isStorageTop(Context c, File d) {
        return d.equals(Util.internalRoot()) || d.equals(Util.sdCardRoot(c));
    }

    /** Adds this section's own folders (also empty ones) to the folder list of the section. */
    static void addTo(Context c, String type, Map<String, List<File>> groups) {
        File root = Util.internalRoot();
        Set<String> wanted = new HashSet<String>(c.getSharedPreferences("section_folders", Context.MODE_PRIVATE)
                .getStringSet(type, new HashSet<String>()));
        for (File d : children(root, type)) wanted.add(d.getAbsolutePath());
        File sd = Util.sdCardRoot(c);
        if (sd != null) for (File d : children(sd, type)) wanted.add(d.getAbsolutePath());
        for (String path : wanted) {
            File d = new File(path);
            if (isStorageTop(c, d) || !d.isDirectory() || groups.containsKey(path)) continue;
            if (madeIn(d, type) || !children(d, type).isEmpty()) groups.put(path, new ArrayList<File>());
        }
        // a folder that is shown inside its parent is not listed a second time
        for (String path : new ArrayList<String>(groups.keySet())) {
            if (path.length() == 0) continue;
            File d = new File(path);
            File parent = d.getParentFile();
            if (madeIn(d, type) && parent != null && !isStorageTop(c, parent)
                    && (groups.containsKey(parent.getAbsolutePath()) || madeIn(parent, type))) {
                groups.remove(path);
            }
        }
    }
}
