package com.wajeeh.filemanager;

import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Environment;
import android.webkit.MimeTypeMap;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public class Util {
    static final Set<String> AUDIO = new HashSet<String>(Arrays.asList(
            "mp3", "m4a", "aac", "wav", "ogg", "oga", "opus", "amr", "awb", "flac", "wma",
            "mid", "midi", "3ga", "m4b", "ac3", "mka", "caf", "aif", "aiff", "dts", "ape", "wv", "mp2"));

    static final Set<String> VIDEO = new HashSet<String>(Arrays.asList(
            "mp4", "mkv", "3gp", "3gpp", "avi", "mov", "wmv", "flv", "webm", "m4v",
            "mpg", "mpeg", "vob", "3g2", "asf", "m2ts", "mts", "ogv", "rm", "rmvb", "divx", "f4v"));

    public static String ext(String name) {
        int i = name.lastIndexOf('.');
        if (i < 0 || i == name.length() - 1) return "";
        return name.substring(i + 1).toLowerCase(Locale.ROOT);
    }

    public static boolean isAudio(File f) {
        return AUDIO.contains(ext(f.getName()));
    }

    public static boolean isVideo(File f) {
        return VIDEO.contains(ext(f.getName()));
    }

    static final Set<String> IMAGE = new HashSet<String>(Arrays.asList(
            "jpg", "jpeg", "jpe", "jfif", "png", "webp", "bmp", "gif", "heic", "heif", "avif", "tif", "tiff"));

    static final Set<String> READING = new HashSet<String>(Arrays.asList(
            "pdf", "txt", "lua", "epub", "rtf", "doc", "docx", "odt", "html", "htm", "md", "markdown",
            "xhtml", "mhtml", "xml", "json", "csv", "log", "ini", "tex", "srt", "lrc",
            "xls", "xlsx", "ods", "ppt", "pptx", "odp", "mobi", "azw", "azw3", "fb2", "djvu", "chm"));

    public static boolean isImage(File f) {
        return IMAGE.contains(ext(f.getName()));
    }

    public static boolean isReading(File f) {
        return READING.contains(ext(f.getName()));
    }

    public static volatile long changeStamp = 0;

    public static volatile int sortMode = 0;

    public static volatile int downloadSortMode = 1;

    private static final String PREFS = "fm_prefs";
    private static final String KEY_HIDDEN = "show_hidden";

    public static boolean showHidden(Context c, String place) {
        try {
            return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_HIDDEN + ":" + place, false);
        } catch (Throwable t) {
            return false;
        }
    }

    public static void setShowHidden(Context c, String place, boolean on) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_HIDDEN + ":" + place, on).apply();
    }

    static boolean isHiddenPath(String path) {
        return path.contains("/.");
    }

    static boolean isPackageFile(File f) {
        String e = ext(f.getName());
        return e.equals("apk") || e.equals("aab") || e.equals("x") || e.equals("exe") || e.equals("msi")
                || e.equals("dll") || e.equals("sys") || e.equals("bat") || e.equals("zip")
                || e.equals("nvda-addon");
    }

    static final String TOOLS_FOLDER = "File Manager Audio Video Tools";

    static File toolFolder(String name) {
        return new File(new File(internalRoot(), TOOLS_FOLDER), name);
    }

    public static File internalRoot() {
        return Environment.getExternalStorageDirectory();
    }

    public static File downloadsDir() {
        return Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
    }

    public static File sdCardRoot(Context ctx) {
        try {
            String primary = internalRoot().getAbsolutePath();
            File[] dirs = ctx.getExternalFilesDirs(null);
            if (dirs != null) {
                for (File d : dirs) {
                    if (d == null) continue;
                    String p = d.getAbsolutePath();
                    int i = p.indexOf("/Android/data");
                    if (i > 0) {
                        String root = p.substring(0, i);
                        if (!root.equals(primary) && !root.startsWith("/storage/emulated")
                                && new File(root).exists()) {
                            return new File(root);
                        }
                    }
                }
            }
            File[] list = new File("/storage").listFiles();
            if (list != null) {
                for (File f : list) {
                    String n = f.getName();
                    if (n.equals("emulated") || n.equals("self") || n.equals("sdcard0")) continue;
                    if (f.isDirectory() && f.canRead()) return f;
                }
            }
        } catch (Throwable t) {
            Logger.log("sdCardRoot error", t);
        }
        return null;
    }

    public static String mimeFor(File f) {
        String m = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext(f.getName()));
        return m == null ? "*/*" : m;
    }

    public static String humanSize(long b) {
        if (b < 1024) return b + " bytes";
        if (b < 1024 * 1024) return String.format(Locale.US, "%.1f KB", b / 1024.0);
        if (b < 1024L * 1024 * 1024) return String.format(Locale.US, "%.1f MB", b / (1024.0 * 1024));
        return String.format(Locale.US, "%.2f GB", b / (1024.0 * 1024 * 1024));
    }

    public static void playFile(Context c, File f) {
        DetailLog.add(DetailLog.FILES, "Play: " + f.getAbsolutePath());
        Intent i = new Intent(c, PlayerActivity.class);
        i.setData(Uri.fromFile(f));
        c.startActivity(i);
    }

    static final Set<String> TEXT = new HashSet<String>(Arrays.asList(
            "txt", "log", "md", "csv", "srt", "lrc", "ini", "lua"));

    public static boolean isViewableText(File f) {
        String e = ext(f.getName());
        return TEXT.contains(e) || (EDITABLE.contains(e) && !e.equals("svg"));
    }

    public static boolean isDocument(File f) {
        String e = ext(f.getName());
        return e.equals("docx") || e.equals("odt");
    }

    static final Set<String> EDITABLE = new HashSet<String>(Arrays.asList(
            "txt", "text", "log", "md", "markdown", "csv", "tsv", "srt", "lrc", "ini", "cfg", "conf",
            "config", "properties", "prop", "lua", "json", "xml", "html", "htm", "xhtml", "css", "js",
            "ts", "java", "kt", "kts", "py", "sh", "bat", "cmd", "yml", "yaml", "toml", "tex", "sql",
            "gradle", "c", "h", "cpp", "hpp", "cs", "php", "rb", "go", "rs", "smali", "vcf", "ics",
            "ass", "ssa", "vtt", "sub", "rc", "list", "m3u", "m3u8", "pls", "url", "env", "dic",
            "aff", "gitignore", "plist", "svg"));

    static final Set<String> NOT_TEXT = new HashSet<String>(Arrays.asList(
            "apk", "apks", "xapk", "zip", "rar", "pdf", "doc", "docx",
            "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp", "epub", "mobi", "azw", "azw3", "djvu",
            "chm", "dex", "so", "jar", "exe", "dll", "bin", "iso", "db", "sqlite", "obb", "ttf", "otf",
            "woff", "woff2", "class", "rtf", "jks", "keystore"));

    public static boolean canEdit(File f) {
        try {
            if (f == null || !f.isFile()) return false;
            String e = ext(f.getName());
            if (EDITABLE.contains(e)) return true;
            if (NOT_TEXT.contains(e) || AUDIO.contains(e) || VIDEO.contains(e) || IMAGE.contains(e)) return false;
            if (f.length() > TextEditorActivity.MAX_EDIT_BYTES) return false;
            return looksLikeText(f);
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean looksLikeText(File f) {
        InputStream in = null;
        try {
            in = new FileInputStream(f);
            byte[] b = new byte[8192];
            int n = in.read(b);
            if (n <= 0) return true;
            if (n >= 2 && ((b[0] == (byte) 0xFF && b[1] == (byte) 0xFE)
                    || (b[0] == (byte) 0xFE && b[1] == (byte) 0xFF))) return true;
            int bad = 0;
            for (int i = 0; i < n; i++) {
                int v = b[i] & 0xFF;
                if (v == 0) return false;
                if (v < 32 && v != 9 && v != 10 && v != 13 && v != 12) bad++;
            }
            return bad * 50 < n;
        } catch (Throwable t) {
            return false;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    public static void openEditor(Context c, File f) {
        DetailLog.add(DetailLog.DOCS, "Edit text: " + f.getAbsolutePath());
        Intent i = new Intent(c, TextEditorActivity.class);
        i.putExtra("path", f.getAbsolutePath());
        c.startActivity(i);
    }

    private static void startViewer(Context c, Class<?> cls, File f) {
        Intent i = new Intent(c, cls);
        i.putExtra("path", f.getAbsolutePath());
        c.startActivity(i);
    }

    public static void openFile(Context c, File f) {
        DetailLog.add(DetailLog.FILES, "Open: " + f.getAbsolutePath());
        if (isAudio(f) || isVideo(f)) {
            playFile(c, f);
            return;
        }
        String e = ext(f.getName());
        if (e.equals("pdf")) {
            startViewer(c, PdfViewerActivity.class, f);
            return;
        }
        if (isViewableText(f)) {
            startViewer(c, TextViewerActivity.class, f);
            return;
        }
        if (isDocument(f)) {
            DocConverter.open(c, f);
            return;
        }
        if (isImage(f)) {
            startViewer(c, PictureViewerActivity.class, f);
            return;
        }
        if (ArchiveUtil.isArchive(f) && c instanceof android.app.Activity) {
            FileOps.archiveChoice((android.app.Activity) c, f, f.getParentFile(), null);
            return;
        }
        openExternal(c, f);
    }

    public static void setHeading(android.view.View v) {
        if (android.os.Build.VERSION.SDK_INT >= 28) v.setAccessibilityHeading(true);
    }

    public static void openExternal(Context c, File f) {
        DetailLog.add(DetailLog.FILES, "Open with another app: " + f.getAbsolutePath());
        try {
            Uri uri = FmFileProvider.getUriForFile(c, f);
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, mimeFor(f));
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            c.startActivity(i);
        } catch (ActivityNotFoundException e) {
            DetailLog.toast(DetailLog.FILES, c, "No app found to open this file", Toast.LENGTH_LONG).show();
            Logger.log("No app to open " + f.getAbsolutePath());
        } catch (Throwable t) {
            DetailLog.toast(DetailLog.FILES, c, "Cannot open this file", Toast.LENGTH_LONG).show();
            Logger.log("openFile error for " + f.getAbsolutePath(), t);
        }
    }

    public static final String TRASH_NAME = ".FileManagerTrash";
    private static int trashCounter = 0;

    public static boolean isInTrash(File f) {
        return TrashCore.isInTrash(f.getAbsolutePath(), TRASH_NAME);
    }

    public static File volumeRoot(Context c, File f) {
        File sd = sdCardRoot(c);
        String p = f.getAbsolutePath();
        if (sd != null) {
            String sp = sd.getAbsolutePath();
            if (p.equals(sp) || p.startsWith(sp + "/")) return sd;
        }
        return internalRoot();
    }

    public static File uniqueFile(File dir, String name) {
        File f = new File(dir, name);
        if (!f.exists()) return f;
        String base = name, ext = "";
        int i = name.lastIndexOf('.');
        if (i > 0) {
            base = name.substring(0, i);
            ext = name.substring(i);
        }
        int n = 1;
        while (true) {
            f = new File(dir, base + " (" + n + ")" + ext);
            if (!f.exists()) return f;
            n++;
        }
    }

    public static boolean isSymlink(File f) {
        try {
            android.system.StructStat st = android.system.Os.lstat(f.getPath());
            return android.system.OsConstants.S_ISLNK(st.st_mode);
        } catch (Throwable t) {
            return false;
        }
    }

    public static long sizeOf(File f) {
        return sizeOf(f, 0);
    }

    private static long sizeOf(File f, int depth) {
        if (isSymlink(f)) return 0;
        if (f.isDirectory()) {
            if (depth > 64) return 0;
            long s = 0;
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) s += sizeOf(k, depth + 1);
            return s;
        }
        return f.length();
    }

    public static int countInside(File dir) {
        return countInside(dir, 0);
    }

    private static int countInside(File dir, int depth) {
        if (!dir.isDirectory() || depth > 64 || isSymlink(dir)) return 0;
        int n = 0;
        File[] kids = dir.listFiles();
        if (kids != null) {
            for (File k : kids) {
                n++;
                n += countInside(k, depth + 1);
            }
        }
        return n;
    }

    public static void scanPath(Context c, String path) {
        if (path == null) return;
        try {
            android.media.MediaScannerConnection.scanFile(c, new String[]{path}, null, null);
        } catch (Throwable ignored) {
        }
    }

    public static boolean deleteRecursive(File f) {
        return FileMover.deleteTree(f);
    }

    public static void copyStream(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[64 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
    }

    public static void copyRecursive(File src, File dst) throws IOException {
        copyRecursive(src, dst, null);
    }

    public static void copyRecursive(File src, File dst, Progress progress) throws IOException {
        FileMover.copyTree(src, dst, progress);
    }

    public static boolean move(File src, File dst) {
        return move(src, dst, null);
    }

    public static boolean move(File src, File dst, Progress progress) {
        return moveChecked(src, dst, progress).state == FileMover.MOVED;
    }

    static FileMover.Result moveChecked(File src, File dst, Progress progress) {
        FileMover.Result r = FileMover.move(src, dst, progress);
        if (r.state != FileMover.MOVED) Logger.log("move " + src + " -> " + dst + ": " + r.error);
        return r;
    }

    private static String readText(File f) {
        try {
            InputStream in = new FileInputStream(f);
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            try {
                copyStream(in, bo);
            } finally {
                in.close();
            }
            return bo.toString("UTF-8");
        } catch (Throwable t) {
            return null;
        }
    }

    public static boolean moveToTrash(Context c, File f) {
        try {
            if (!f.exists() || isProtectedFromDelete(c, f)) return false;
            String id = System.currentTimeMillis() + "_" + (trashCounter++);
            FileMover.Result r = TrashCore.putIn(new File(volumeRoot(c, f), TRASH_NAME), f, id);
            if (r.state == FileMover.FAILED) {
                Logger.log("moveToTrash failed for " + f.getAbsolutePath() + ": " + r.error);
                return false;
            }
            if (r.state == FileMover.ORIGINAL_STAYS) {
                Logger.log("Moved to trash, but part of the original could not be removed: " + f.getAbsolutePath());
            }
            Logger.log("Moved to trash: " + f.getAbsolutePath());
            scanPath(c, f.getParent());
            return true;
        } catch (Throwable t) {
            Logger.log("moveToTrash error", t);
            return false;
        }
    }

    public static boolean isProtectedFromDelete(Context c, File f) {
        List<File> roots = new ArrayList<File>();
        roots.add(internalRoot());
        File sd = sdCardRoot(c);
        if (sd != null) roots.add(sd);
        return TrashCore.isProtected(f, roots);
    }

    public static class TrashItem {
        public File holder;
        public File item;
        public File originFile;
        public String origin;
        public long time;
    }

    public static List<TrashItem> listTrash(Context c) {
        List<TrashItem> out = new ArrayList<TrashItem>();
        List<File> roots = new ArrayList<File>();
        roots.add(internalRoot());
        File sd = sdCardRoot(c);
        if (sd != null) roots.add(sd);
        for (File r : roots) {
            File trash = new File(r, TRASH_NAME);
            File[] holders = trash.listFiles();
            if (holders == null) continue;
            for (File h : holders) {
                if (!h.isDirectory()) continue;
                File[] kids = h.listFiles();
                if (kids == null || kids.length == 0) {
                    deleteRecursive(h);
                    continue;
                }
                TrashItem t = new TrashItem();
                t.holder = h;
                t.item = kids[0];
                t.originFile = new File(trash, h.getName() + ".origin");
                t.origin = readText(t.originFile);
                try {
                    t.time = Long.parseLong(h.getName().split("_")[0]);
                } catch (Throwable e) {
                    t.time = h.lastModified();
                }
                out.add(t);
            }
        }
        Collections.sort(out, new Comparator<TrashItem>() {
            @Override
            public int compare(TrashItem a, TrashItem b) {
                return a.time < b.time ? 1 : (a.time > b.time ? -1 : 0);
            }
        });
        return out;
    }

    public static int trashDays(Context c) {
        return c.getSharedPreferences("trash", Context.MODE_PRIVATE).getInt("days", 0);
    }

    public static void setTrashDays(Context c, int days) {
        c.getSharedPreferences("trash", Context.MODE_PRIVATE).edit().putInt("days", days).apply();
    }

    public static int autoPurge(Context c) {
        int days = trashDays(c);
        if (days <= 0) return 0;
        long cutoff = System.currentTimeMillis() - days * 86400000L;
        int n = 0;
        for (TrashItem t : listTrash(c)) {
            if (t.time > 0 && t.time < cutoff) {
                purge(t);
                n++;
            }
        }
        if (n > 0) Logger.log("Trash: " + n + " old items deleted automatically");
        return n;
    }

    public static String restore(TrashItem t) {
        DetailLog.add(DetailLog.FILES, "Restore from Trash: " + t.item.getName());
        File dest = TrashCore.restore(t.holder, t.item, t.originFile, t.origin,
                new File(internalRoot(), "Restored"));
        if (dest == null) return "Could not restore";
        return "Restored to " + dest.getAbsolutePath();
    }

    public static boolean purge(TrashItem t) {
        DetailLog.add(DetailLog.FILES, "Delete permanently from Trash: " + t.item.getName());
        return TrashCore.purge(t.holder, t.originFile);
    }

    public static void share(Context c, File f) {
        DetailLog.add(DetailLog.FILES, "Share: " + f.getAbsolutePath());
        try {
            if (f.isDirectory()) {
                DetailLog.toast(DetailLog.FILES, c, "Folders cannot be shared. Zip the folder first.", Toast.LENGTH_LONG).show();
                return;
            }
            if (!f.isFile() || !f.canRead()) {
                DetailLog.toast(DetailLog.FILES, c, "This file cannot be read, so it cannot be shared", Toast.LENGTH_LONG).show();
                return;
            }
            Uri uri = FmFileProvider.getUriForFile(c, f);
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType(mimeFor(f));
            i.putExtra(Intent.EXTRA_STREAM, uri);
            i.setClipData(ClipData.newRawUri(f.getName(), uri));
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            Intent chooser = Intent.createChooser(i, "Share");
            chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            if (!(c instanceof android.app.Activity)) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(chooser);
        } catch (Throwable t) {
            DetailLog.toast(DetailLog.FILES, c, "Cannot share this file", Toast.LENGTH_LONG).show();
            Logger.log("share error for " + f.getAbsolutePath(), t);
        }
    }
}
