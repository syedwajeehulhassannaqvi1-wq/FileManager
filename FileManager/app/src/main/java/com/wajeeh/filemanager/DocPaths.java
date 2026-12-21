package com.wajeeh.filemanager;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.List;

/**
 * Safety rules for what other apps may reach through FmDocumentsProvider.
 * A document address is the full path of the file. It is only accepted when the real path
 * (after resolving "..", and shortcuts) is inside the Internal Storage or the Memory Card,
 * and never inside the Trash folder. No Android classes are used here.
 */
final class DocPaths {

    private DocPaths() {
    }

    static boolean isInside(File root, File f) {
        try {
            String r = root.getCanonicalPath();
            String p = f.getCanonicalPath();
            return p.equals(r) || p.startsWith(r.endsWith("/") ? r : r + "/");
        } catch (IOException e) {
            return false;
        }
    }

    static boolean isRoot(File f, List<File> roots) {
        try {
            String p = f.getCanonicalPath();
            for (File r : roots) {
                if (r != null && p.equals(r.getCanonicalPath())) return true;
            }
        } catch (IOException ignored) {
        }
        return false;
    }

    /** The file for a document address, or FileNotFoundException when it is outside the storages or in Trash. */
    static File resolve(String docId, List<File> roots) throws FileNotFoundException {
        if (docId == null || docId.length() == 0 || docId.charAt(0) != '/') throw new FileNotFoundException("Bad document");
        File f = new File(docId);
        boolean ok = false;
        for (File r : roots) {
            if (r != null && isInside(r, f)) {
                ok = true;
                break;
            }
        }
        if (!ok) throw new FileNotFoundException("Not inside the storage");
        String p = docId.replace('\\', '/');
        if (p.contains("/" + Util.TRASH_NAME + "/") || p.endsWith("/" + Util.TRASH_NAME)) {
            throw new FileNotFoundException("Trash is not shared");
        }
        return f;
    }

    /** A file name that cannot escape its folder. */
    static String safeName(String name) {
        String n = name == null ? "" : name;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n.length(); i++) {
            char c = n.charAt(i);
            sb.append(c == '/' || c == '\\' || c == 0 || c < 32 ? '_' : c);
        }
        String s = sb.toString().trim();
        if (s.length() > 200) s = s.substring(0, 200);
        if (s.length() == 0 || s.equals(".") || s.equals("..")) s = "file";
        return s;
    }

    /** Adds the ending that belongs to the type when the name has none (e.g. "photo" + jpg = "photo.jpg"). */
    static String withExtension(String name, String ext) {
        if (ext == null || ext.length() == 0) return name;
        int dot = name.lastIndexOf('.');
        if (dot > 0 && dot < name.length() - 1) return name;
        return name + "." + ext;
    }
}
