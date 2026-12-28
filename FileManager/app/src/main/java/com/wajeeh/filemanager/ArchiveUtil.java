package com.wajeeh.filemanager;

import com.wajeeh.fmarchive.BZip2InputStream;
import com.wajeeh.fmarchive.SevenZEntry;
import com.wajeeh.fmarchive.SevenZPasswordException;
import com.wajeeh.fmarchive.SevenZReader;
import com.wajeeh.fmarchive.SevenZWriter;
import com.wajeeh.fmarchive.XZInputStream;
import com.wajeeh.fmarchive.ZipAesWriter;
import com.wajeeh.fmarchive.ZipPlainWriter;
import com.wajeeh.fmarchive.ZipPasswordException;
import com.wajeeh.fmarchive.ZipReader;
import com.wajeeh.fmarchive.TarEntry;
import com.wajeeh.fmarchive.TarInputStream;
import com.wajeeh.fmarchive.TarOutputStream;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.util.Arrays;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import java.util.Locale;

/**
 * Archives: extract zip (also password / AES zip), 7z, tar, tar.gz, tar.bz2, tar.xz, gz, bz2, xz
 * and create zip (also with password), 7z, tar, tar.gz.
 */
public final class ArchiveUtil {

    private ArchiveUtil() {
    }

    /** Thrown when an archive needs a password (or the given password is wrong). */
    public static class PasswordNeededException extends IOException {
        public final boolean wrong;

        public PasswordNeededException(boolean wrong) {
            super(wrong ? "Wrong password" : "This archive needs a password");
            this.wrong = wrong;
        }
    }

    public static final String K_ZIP = "zip";
    public static final String K_7Z = "7z";
    public static final String K_TAR = "tar";
    public static final String K_TARGZ = "targz";
    public static final String K_TARBZ2 = "tarbz2";
    public static final String K_TARXZ = "tarxz";
    public static final String K_GZ = "gz";
    public static final String K_BZ2 = "bz2";
    public static final String K_XZ = "xz";

    private static final String[] SUFFIXES = {
            ".tar.gz", ".tgz", ".tar.bz2", ".tbz2", ".tbz", ".tar.xz", ".txz", ".tar",
            ".zip", ".cbz", ".7z", ".gz", ".bz2", ".xz"
    };

    public static String kind(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        if (n.endsWith(".tar.gz") || n.endsWith(".tgz")) return K_TARGZ;
        if (n.endsWith(".tar.bz2") || n.endsWith(".tbz2") || n.endsWith(".tbz")) return K_TARBZ2;
        if (n.endsWith(".tar.xz") || n.endsWith(".txz")) return K_TARXZ;
        if (n.endsWith(".tar")) return K_TAR;
        if (n.endsWith(".zip") || n.endsWith(".cbz")) return K_ZIP;
        if (n.endsWith(".7z")) return K_7Z;
        if (n.endsWith(".gz")) return K_GZ;
        if (n.endsWith(".bz2")) return K_BZ2;
        if (n.endsWith(".xz")) return K_XZ;
        return null;
    }

    public static boolean isArchive(File f) {
        return f != null && f.isFile() && kind(f.getName()) != null;
    }

    /** File name without the archive ending, e.g. "photos.tar.gz" becomes "photos". */
    public static String baseName(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        for (String s : SUFFIXES) {
            if (n.endsWith(s) && name.length() > s.length()) return name.substring(0, name.length() - s.length());
        }
        return name.length() == 0 ? "extracted" : name;
    }

    // ------------------------------------------------------------------ extract
    //
    // Rules: nothing is ever lost or overwritten.
    //  - every file and every (also empty) folder of the archive is written where it belongs;
    //  - if a name already exists, the new item is saved as "name (1)", the old one stays untouched;
    //  - one bad item never stops the others; a report tells what could not be saved;
    //  - unsafe paths ("../", "/", "C:\") are cleaned instead of dropped, so the file is still saved inside.

    public static final int SKIP = 0, OVERWRITE = 1, KEEP_BOTH = 2;

    /** Asked (from the background thread) what to do with a file that already exists. Returns SKIP, OVERWRITE or KEEP_BOTH. */
    public interface Resolver {
        int resolve(File existing);
    }

    /** What happened while extracting. */
    public static class Result {
        public int files, dirs, failed, renamed, skipped, links, existing, overwritten;
        public String firstError;
        public String note;
        /** Decides what happens to a file that already exists. null: keep both (the new one gets a number). */
        Resolver resolver;
        boolean justSkippedExisting;
        /** The archive being read: it is never replaced by one of its own entries. */
        File source;

        // ---- progress (all optional: progress == null means nobody is watching)
        Progress progress;
        /** true: the total counts the unpacked bytes of the entries; false: it counts bytes of the archive file read. */
        boolean byBytes;
        long expected, boundary;
        /** Folders already made (or renamed because a file had the name), so every file lands in the same one. */
        final java.util.Map<String, File> dirMap = new java.util.HashMap<String, File>();
        String lastDirKey;
        byte[] buf;

        /** An entry starts. size = unpacked size, or -1 if not known. */
        void begin(String name, long size) {
            if (progress == null) return;
            progress.setItem(name);
            if (byBytes) boundary = expected + Math.max(size, 0) + 1;
        }

        /** The entry is finished, saved or skipped: the bar is at least at the end of it. */
        void end() {
            if (progress == null || !byBytes) return;
            expected = boundary;
            progress.advanceTo(expected);
        }

        void fail(String name, Throwable t) {
            failed++;
            if (firstError == null) firstError = name + ": " + t.getMessage();
            Logger.log("Extract failed for " + name, t);
        }

        public boolean hasProblems() {
            return failed > 0 || skipped > 0 || existing > 0 || overwritten > 0 || note != null;
        }

        public String summary() {
            StringBuilder sb = new StringBuilder();
            sb.append("Extracted ").append(files).append(files == 1 ? " file" : " files")
                    .append(" and ").append(dirs).append(dirs == 1 ? " folder." : " folders.");
            if (renamed > 0) {
                sb.append("\n").append(renamed).append(" name(s) already existed, so the new ones were saved with a number,")
                        .append(" for example name (1). Nothing was overwritten.");
            }
            if (overwritten > 0) {
                sb.append("\n").append(overwritten).append(overwritten == 1 ? " file was" : " files were")
                        .append(" replaced by the new version.");
            }
            if (existing > 0) {
                sb.append("\n").append(existing).append(existing == 1 ? " file was" : " files were")
                        .append(" skipped because they already existed.");
            }
            if (links > 0) {
                sb.append("\n").append(links).append(" link(s) were saved as normal copies of what they point to,")
                        .append(" because phone storage cannot hold links.");
            }
            if (skipped > 0) {
                sb.append("\n").append(skipped).append(" item(s) were skipped: special entries, or links whose")
                        .append(" target is not inside the archive.");
            }
            if (failed > 0) {
                sb.append("\n").append(failed).append(" item(s) could not be saved. First problem: ").append(firstError);
            }
            if (note != null) sb.append("\n").append(note);
            return sb.toString();
        }
    }

    public static Result extractInto(File archive, File outDir, String password) throws IOException {
        return extractInto(archive, outDir, password, null);
    }

    public static Result extractInto(File archive, File outDir, String password, Resolver resolver) throws IOException {
        return extractInto(archive, outDir, password, resolver, null);
    }

    /** Same, and progress (may be null) is told how far the extraction really is. */
    public static Result extractInto(File archive, File outDir, String password, Resolver resolver,
                                     Progress progress) throws IOException {
        String k = kind(archive.getName());
        if (k == null) throw new IOException("This archive type is not supported");
        if (!outDir.exists() && !outDir.mkdirs()) throw new IOException("Cannot create the folder " + outDir.getName());
        Result r = new Result();
        r.resolver = resolver;
        r.source = archive;
        r.progress = progress;
        if (progress != null) {
            // archives that are read from start to end (tar, gz ...) are measured by the bytes of the archive read
            progress.setTotal(archive.length());
        }
        if (K_ZIP.equals(k)) {
            extractZip(archive, outDir, password, r);
        } else if (K_7Z.equals(k)) {
            extract7z(archive, outDir, password, r);
        } else if (K_GZ.equals(k) || K_BZ2.equals(k) || K_XZ.equals(k)) {
            extractSingle(archive, outDir, k, r);
        } else {
            extractTar(archive, outDir, k, r);
        }
        return r;
    }

    private static String safeName(String p) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < p.length(); i++) {
            char c = p.charAt(i);
            if (c < 32 || "\\:*?\"<>|".indexOf(c) >= 0) sb.append('_');
            else sb.append(c);
        }
        String n = sb.toString();
        if (n.length() > 200) {
            int dot = n.lastIndexOf('.');
            String ext = (dot > 0 && n.length() - dot <= 10) ? n.substring(dot) : "";
            n = n.substring(0, 200 - ext.length()) + ext;
        }
        while (n.endsWith(".") || n.endsWith(" ")) n = n.substring(0, n.length() - 1);
        return n.length() == 0 ? "_" : n;
    }

    /**
     * Where an archive entry goes inside outDir. Parent folders are created. Never returns a path outside
     * outDir. If the name is taken by something else, a free numbered name is returned instead.
     */
    private static File place(File outDir, String raw, boolean isDir, Result r, boolean sanitize) {
        String n = raw.replace('\\', '/');
        java.util.List<String> parts = new java.util.ArrayList<String>();
        for (String p : n.split("/")) {
            if (p.length() == 0 || p.equals(".") || p.equals("..")) continue;
            parts.add(sanitize ? safeName(p) : p);
        }
        if (parts.isEmpty()) return null;
        File cur = outDir;
        int last = parts.size() - 1;
        StringBuilder key = new StringBuilder(sanitize ? "s" : "r");
        for (int i = 0; i < last; i++) {
            key.append('/').append(parts.get(i));
            String ks = key.toString();
            File d = r.dirMap.get(ks);
            if (d == null) {
                d = new File(cur, parts.get(i));
                if (d.exists() && !d.isDirectory()) {
                    d = Util.uniqueFile(cur, parts.get(i));
                    r.renamed++;
                }
                d.mkdirs();
                r.dirMap.put(ks, d);   // the next file of this folder goes to the very same place
            }
            cur = d;
        }
        String leaf = parts.get(last);
        key.append('/').append(leaf);
        r.lastDirKey = isDir ? key.toString() : null;
        if (isDir) {
            File known = r.dirMap.get(key.toString());
            if (known != null) return known;
        }
        File t = new File(cur, leaf);
        if (t.exists() && !(isDir && t.isDirectory())) {
            if (!isDir && t.isFile() && r.resolver != null) {
                int d = r.resolver.resolve(t);
                if (d == SKIP) {
                    r.existing++;
                    r.justSkippedExisting = true;
                    return null;
                }
                if (d == OVERWRITE && !t.equals(r.source)) {
                    r.overwritten++;
                    return t;
                }
            }
            t = Util.uniqueFile(cur, leaf);
            r.renamed++;
        }
        return t;
    }

    private static File saveDir(File outDir, String name, Result r) {
        for (int attempt = 0; attempt < 2; attempt++) {
            File d = place(outDir, name, true, r, attempt == 1);
            if (d == null) return null;
            if (d.isDirectory() || d.mkdirs()) {
                r.dirs++;
                if (r.lastDirKey != null) r.dirMap.put(r.lastDirKey, d);
                return d;
            }
            if (attempt == 1) r.fail(name, new IOException("cannot create folder"));
        }
        return null;
    }

    /** Writes one file entry from "in" (which is not closed here). Returns the saved file, or null.
     *  Only a password problem is thrown, so that the person is asked again. */
    private static File saveEntry(File outDir, String name, long time, InputStream in, Result r)
            throws PasswordNeededException {
        for (int attempt = 0; attempt < 2; attempt++) {
            File t = place(outDir, name, false, r, attempt == 1);
            if (t == null) {
                if (!r.justSkippedExisting) r.skipped++;   // skipped on purpose (it already existed) is not an error
                r.justSkippedExisting = false;
                return null;
            }
            // an existing file is replaced only after the new one is complete
            boolean replacing = t.exists();
            File w = replacing ? new File(t.getParentFile(), ".fm-part-" + System.nanoTime()) : t;
            OutputStream os;
            try {
                os = new FileOutputStream(w);
            } catch (IOException e) {
                if (replacing) r.overwritten--;
                if (attempt == 0) continue;   // try again with a cleaned-up file name
                r.fail(name, e);
                return null;
            }
            boolean ok = false;
            try {
                if (r.buf == null) r.buf = new byte[128 * 1024];
                byte[] buf = r.buf;
                boolean count = r.progress != null && r.byBytes;
                int n;
                while ((n = in.read(buf)) != -1) {
                    os.write(buf, 0, n);
                    if (count) r.progress.add(n);
                }
                os.close();
                if (replacing && !w.renameTo(t)) throw new IOException("The old file could not be replaced");
                ok = true;
            } catch (SevenZPasswordException e) {
                throw new PasswordNeededException(e.wrong);
            } catch (ZipPasswordException e) {
                throw new PasswordNeededException(e.wrong);
            } catch (IOException e) {
                r.fail(name, e);
                return null;
            } finally {
                if (!ok) {
                    try {
                        os.close();
                    } catch (Throwable ignored) {
                        // the unfinished file is removed anyway
                    }
                    w.delete();   // only what this attempt wrote, never the person's old file
                    if (replacing) r.overwritten--;
                }
            }
            if (time > 0) t.setLastModified(time);
            r.files++;
            return t;
        }
        return null;
    }

    // ---- zip

    private static void extractZip(File archive, File outDir, String password, Result r) throws IOException {
        ZipReader zr = null;
        try {
            zr = new ZipReader(archive);
        } catch (IOException e) {
            zr = null;   // damaged table of contents: the plain readers below try their best
        }
        if (zr == null) {
            extractZipStream(archive, outDir, r);
            return;
        }
        boolean locked = zr.isEncrypted();
        try {
            if (locked && (password == null || password.length() == 0)) throw new PasswordNeededException(false);
            if (locked) try {
                zr.checkPassword(password);
            } catch (ZipPasswordException e) {
                throw new PasswordNeededException(e.wrong);
            }
            if (r.progress != null) {
                long tot = 0;
                for (ZipReader.Entry e : zr.entries()) tot += Math.max(e.size, 0) + 1;
                r.byBytes = true;
                r.progress.setTotal(tot);
            }
            for (ZipReader.Entry e : zr.entries()) {
                r.begin(e.name, e.size);
                if (e.directory) {
                    saveDir(outDir, e.name, r);
                    r.end();
                    continue;
                }
                InputStream in = null;
                try {
                    in = zr.open(e, password);
                    saveEntry(outDir, e.name, e.time, in, r);
                } catch (ZipPasswordException pe) {
                    throw new PasswordNeededException(pe.wrong);
                } catch (PasswordNeededException pne) {
                    throw pne;
                } catch (IOException ex) {
                    r.fail(e.name, ex);
                } catch (RuntimeException ex) {
                    r.fail(e.name, ex);   // one bad entry must never stop the others
                } finally {
                    if (in != null) try { in.close(); } catch (Throwable ignored) { }
                }
                r.end();
            }
            java.util.Set<String> top = new java.util.HashSet<String>(), hidden = new java.util.HashSet<String>();
            for (ZipReader.Entry e : zr.entries()) {
                String[] p = e.name.replace('\\', '/').replaceFirst("^/+", "").split("/");
                if (p.length > 1 || e.directory) {
                    top.add(p[0]);
                    if (p[0].startsWith(".")) hidden.add(p[0]);
                }
            }
            r.note = "Top-level folders in this zip: " + top.size()
                    + (hidden.isEmpty() ? "" : ". Hidden folders " + hidden + " are visible only with Show Hidden Files");
        } finally {
            zr.close();
        }
    }

    /** Fallback for zips with a damaged table of contents: read from the start. */
    private static void extractZipStream(File archive, File outDir, Result r) throws IOException {
        java.util.zip.ZipInputStream zis = new java.util.zip.ZipInputStream(
                new BufferedInputStream(new CountingInputStream(new FileInputStream(archive), r.progress), 65536),
                Charset.forName("UTF-8"));
        try {
            java.util.zip.ZipEntry ze;
            try {
                while ((ze = zis.getNextEntry()) != null) {
                    r.begin(ze.getName(), -1);
                    if (ze.isDirectory()) saveDir(outDir, ze.getName(), r);
                    else saveEntry(outDir, ze.getName(), ze.getTime(), zis, r);
                    zis.closeEntry();
                }
            } catch (IOException e) {
                r.note = "The zip file seems damaged; extracted what could be read. " + e.getMessage();
            } catch (IllegalArgumentException e) {
                r.note = "Some names inside the zip could not be read. " + e.getMessage();
            }
        } finally {
            zis.close();
        }
    }

    // ---- 7z

    private static void extract7z(File archive, File outDir, String password, Result r) throws IOException {
        SevenZReader sz = null;
        try {
            try {
                sz = new SevenZReader(archive, password);
            } catch (SevenZPasswordException e) {
                throw new PasswordNeededException(e.wrong);
            }
            if (r.progress != null) {
                long tot = 0;
                SevenZEntry[] all = sz.getEntries();
                if (all != null) for (SevenZEntry en : all) tot += Math.max(en.getSize(), 0) + 1;
                r.byBytes = true;
                r.progress.setTotal(tot);
            }
            final SevenZReader fsz = sz;
            InputStream cur = new InputStream() {
                @Override public int read() throws IOException {
                    byte[] one = new byte[1];
                    int n = read(one, 0, 1);
                    return n <= 0 ? -1 : (one[0] & 0xff);
                }

                @Override public int read(byte[] b, int off, int len) throws IOException {
                    return fsz.read(b, off, len);
                }
            };
            try {
                SevenZEntry e;
                while ((e = sz.getNextEntry()) != null) {
                    r.begin(e.getName(), e.getSize());
                    if (e.isDirectory()) {
                        saveDir(outDir, e.getName(), r);
                        r.end();
                        continue;
                    }
                    long t = e.hasLastModified() ? e.getLastModified() : 0;
                    saveEntry(outDir, e.getName(), t, cur, r);
                    r.end();
                }
            } catch (SevenZPasswordException pe) {
                throw new PasswordNeededException(pe.wrong);
            } catch (PasswordNeededException pne) {
                throw pne;
            } catch (IOException e) {
                r.note = "The 7z file stopped early (damaged or wrong password?): " + e.getMessage();
            }
        } finally {
            if (sz != null) {
                try {
                    sz.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    // ---- tar, gz, bz2, xz

    /** Counts the bytes read from the archive file, so streamed formats can show a real percentage too. */
    private static final class CountingInputStream extends java.io.FilterInputStream {
        private final Progress p;

        CountingInputStream(InputStream in, Progress p) {
            super(in);
            this.p = p;
        }

        @Override public int read() throws IOException {
            int b = in.read();
            if (b >= 0 && p != null) p.add(1);
            return b;
        }

        @Override public int read(byte[] b, int off, int len) throws IOException {
            int n = in.read(b, off, len);
            if (n > 0 && p != null) p.add(n);
            return n;
        }

        @Override public long skip(long n) throws IOException {
            long sk = in.skip(n);
            if (sk > 0 && p != null) p.add(sk);
            return sk;
        }
    }

    private static InputStream decompress(File archive, String k, Result r) throws IOException {
        InputStream raw = new BufferedInputStream(new CountingInputStream(new FileInputStream(archive), r.progress), 65536);
        try {
            if (K_TARGZ.equals(k) || K_GZ.equals(k)) return new GZIPInputStream(raw, 65536);
            if (K_TARBZ2.equals(k) || K_BZ2.equals(k)) return new BZip2InputStream(raw);
            if (K_TARXZ.equals(k) || K_XZ.equals(k)) return new XZInputStream(raw);
        } catch (IOException e) {
            raw.close();
            throw e;
        }
        return raw;
    }

    private static void extractSingle(File archive, File outDir, String k, Result r) throws IOException {
        InputStream in = decompress(archive, k, r);
        try {
            saveEntry(outDir, baseName(archive.getName()), archive.lastModified(), in, r);
        } finally {
            in.close();
        }
    }

    /** Cleans a path inside an archive: no "." or ".." parts, forward slashes only. */
    private static String norm(String p) {
        java.util.ArrayList<String> st = new java.util.ArrayList<String>();
        for (String x : p.replace('\\', '/').split("/")) {
            if (x.length() == 0 || x.equals(".")) continue;
            if (x.equals("..")) {
                if (!st.isEmpty()) st.remove(st.size() - 1);
                continue;
            }
            st.add(x);
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < st.size(); i++) {
            if (i > 0) sb.append('/');
            sb.append(st.get(i));
        }
        return sb.toString();
    }

    private static void extractTar(File archive, File outDir, String k, Result r) throws IOException {
        InputStream dec = decompress(archive, k, r);
        TarInputStream tis = new TarInputStream(dec);
        java.util.Map<String, File> placed = new java.util.HashMap<String, File>();
        java.util.List<String[]> links = new java.util.ArrayList<String[]>();
        try {
            TarEntry te;
            try {
                while ((te = tis.getNextEntry()) != null) {
                    r.begin(te.getName(), -1);
                    if (te.isDirectory()) {
                        File d = saveDir(outDir, te.getName(), r);
                        if (d != null) placed.put(norm(te.getName()), d);
                    } else if (te.isFile()) {
                        long t = te.getModifiedMillis();
                        File f = saveEntry(outDir, te.getName(), t, tis, r);
                        if (f != null) placed.put(norm(te.getName()), f);
                    } else if (te.isSymbolicLink() || te.isHardLink()) {
                        links.add(new String[]{te.getName(), te.getLinkName(), te.isSymbolicLink() ? "s" : "h"});
                    } else {
                        r.skipped++;   // device, pipe, sparse file or another special entry
                    }
                }
            } catch (IOException e) {
                r.note = "The archive stopped early (damaged?): " + e.getMessage();
            }
        } finally {
            tis.close();
        }
        resolveLinks(outDir, links, placed, r);
    }

    /**
     * Phone storage cannot hold links, so each link becomes a normal copy of what it points to
     * (nothing from the archive is lost). Links to links are followed.
     */
    private static void resolveLinks(File outDir, java.util.List<String[]> links, java.util.Map<String, File> placed,
                                     Result r) {
        java.util.List<String[]> pending = new java.util.ArrayList<String[]>(links);
        for (int pass = 0; pass < 6 && !pending.isEmpty(); pass++) {
            java.util.List<String[]> next = new java.util.ArrayList<String[]>();
            for (String[] l : pending) {
                String name = l[0], target = l[1];
                boolean sym = "s".equals(l[2]);
                if (target == null || target.length() == 0) {
                    r.skipped++;
                    continue;
                }
                String key;
                if (sym) {
                    String me = norm(name);
                    int slash = me.lastIndexOf('/');
                    String base = slash < 0 ? "" : me.substring(0, slash);
                    key = target.startsWith("/") ? norm(target) : norm(base.length() == 0 ? target : base + "/" + target);
                } else {
                    key = norm(target);
                }
                File src = placed.get(key);
                if (src == null || !src.exists()) {
                    next.add(l);
                    continue;
                }
                try {
                    if (src.isDirectory()) {
                        String sp = src.getCanonicalPath() + File.separator;
                        File probe = place(outDir, name, true, new Result(), false);
                        if (probe != null && (probe.getCanonicalPath() + File.separator).startsWith(sp)) {
                            r.skipped++;   // a folder link pointing into itself
                            continue;
                        }
                    }
                    File dest = place(outDir, name, src.isDirectory(), r, false);
                    if (dest == null) {
                        r.skipped++;
                        continue;
                    }
                    Util.copyRecursive(src, dest);
                    placed.put(norm(name), dest);
                    r.links++;
                } catch (IOException e) {
                    r.fail(name, e);
                }
            }
            if (next.size() == pending.size()) {
                pending = next;
                break;
            }
            pending = next;
        }
        r.skipped += pending.size();
    }

    // ------------------------------------------------------------------ create

    public static final String[] FORMAT_LABELS = {
            "Zip (.zip)",
            "Zip with password (.zip, AES 256)",
            "7-Zip (.7z)",
            "TAR (.tar)",
            "TAR + GZip (.tar.gz)"
    };
    public static final String[] FORMAT_EXT = {".zip", ".zip", ".7z", ".tar", ".tar.gz"};

    /** Creates an archive of src (file or folder) next to it. formatIndex is an index of FORMAT_LABELS. */
    public static File create(File src, int formatIndex, String password) throws IOException {
        return create(src, formatIndex, password, new int[1]);
    }

    /** skipped[0] counts the files that could not be read and were left out. */
    public static File create(File src, int formatIndex, String password, int[] skipped) throws IOException {
        File out = Util.uniqueFile(src.getParentFile(), src.getName() + FORMAT_EXT[formatIndex]);
        boolean ok = false;
        try {
            if (formatIndex == 0 || formatIndex == 1) {
                java.util.List<File> one = new java.util.ArrayList<File>();
                one.add(src);
                zipMany(one, out, formatIndex == 1 ? password : null, skipped);
            } else if (formatIndex == 2) {
                create7z(src, out, skipped);
            } else {
                createTar(src, out, formatIndex == 4, skipped);
            }
            ok = true;
            return out;
        } finally {
            if (!ok) out.delete();
        }
    }

    /** One zip file holding several files / folders, without a password. */
    public static void zipMany(java.util.List<File> srcs, File out) throws IOException {
        zipMany(srcs, out, null, new int[1]);
    }

    public static void zipMany(java.util.List<File> srcs, File out, int[] skipped) throws IOException {
        zipMany(srcs, out, null, skipped);
    }

    /**
     * One zip file holding several files / folders. With a password (not null, not empty) it is a WinZip AES-256
     * zip, otherwise an ordinary zip. Both are written by our own writers. A half-written file is deleted on error.
     */
    public static void zipMany(java.util.List<File> srcs, File out, String password, int[] skipped)
            throws IOException {
        boolean secret = password != null && password.length() > 0;
        ZipPlainWriter plain = null;
        ZipAesWriter aes = null;
        try {
            if (secret) aes = new ZipAesWriter(out, password);
            else plain = new ZipPlainWriter(out);
            java.util.Set<String> used = new java.util.HashSet<String>();
            for (File f : srcs) zipAdd(plain, aes, f, freeEntryName(f, used), out, 0, skipped);
            if (secret) aes.finish();
            else plain.finish();
        } catch (IOException e) {
            closeQuietly(plain, aes);
            out.delete();
            throw e;
        } catch (RuntimeException e) {
            closeQuietly(plain, aes);
            out.delete();
            throw e;
        }
        if (secret) aes.close();
        else plain.close();
    }

    /** Files chosen from different folders can have the same name: the later ones get a number. */
    private static String freeEntryName(File f, java.util.Set<String> used) {
        String name = f.getName();
        int dot = f.isDirectory() ? -1 : name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        // phone storage does not tell upper and lower case apart
        for (int n = 1; !used.add(name.toLowerCase(Locale.ROOT)); n++) name = base + " (" + n + ")" + ext;
        return name;
    }

    private static void closeQuietly(ZipPlainWriter plain, ZipAesWriter aes) {
        try {
            if (plain != null) plain.close();
        } catch (Throwable ignored) {
        }
        try {
            if (aes != null) aes.close();
        } catch (Throwable ignored) {
        }
    }

    private static void zipAdd(ZipPlainWriter plain, ZipAesWriter aes, File f, String name, File skip, int depth,
                               int[] skipped) throws IOException {
        if (f.equals(skip)) return;
        if (f.isDirectory()) {
            if (depth > 64 || Util.isSymlink(f)) {
                skipped[0]++;
                return;
            }
            if (aes != null) aes.addDirectory(name, f.lastModified());
            else plain.addDirectory(name, f.lastModified());
            File[] kids = f.listFiles();
            if (kids == null) {
                skipped[0]++;
            } else {
                for (File k : kids) zipAdd(plain, aes, k, name + "/" + k.getName(), skip, depth + 1, skipped);
            }
        } else {
            InputStream in;
            try {
                in = new FileInputStream(f);   // opened first: an unreadable file leaves no half entry behind
            } catch (IOException e) {
                Logger.log("zip: cannot read " + f, e);
                skipped[0]++;
                return;
            }
            try {
                if (aes != null) aes.addFile(name, f.lastModified(), in);
                else plain.addFile(name, f.lastModified(), in);
            } finally {
                in.close();
            }
        }
    }

    private static void create7z(File src, File out, int[] skipped) throws IOException {
        SevenZWriter so = new SevenZWriter(out);
        try {
            add7z(so, src, src.getName(), out, 0, skipped);
            so.finish();
        } finally {
            so.close();
        }
    }

    private static void add7z(SevenZWriter so, File f, String name, File skip, int depth, int[] skipped)
            throws IOException {
        if (f.equals(skip)) return;
        if (f.isDirectory()) {
            if (depth > 64 || Util.isSymlink(f)) {
                skipped[0]++;
                return;
            }
            so.putEntry(name, f.lastModified(), true);
            so.closeEntry();
            File[] kids = f.listFiles();
            if (kids == null) {
                skipped[0]++;
            } else {
                for (File k : kids) add7z(so, k, name + "/" + k.getName(), skip, depth + 1, skipped);
            }
        } else {
            InputStream in = null;
            if (f.length() > 0) {
                try {
                    in = new FileInputStream(f);
                } catch (IOException ex) {
                    Logger.log("7z: cannot read " + f, ex);
                    skipped[0]++;
                    return;
                }
            }
            try {
                so.putEntry(name, f.lastModified(), false);
                if (in != null) {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) so.write(buf, 0, n);
                }
                so.closeEntry();
            } finally {
                if (in != null) in.close();
            }
        }
    }

    private static void createTar(File src, File out, boolean gzip, int[] skipped) throws IOException {
        OutputStream os = new BufferedOutputStream(new FileOutputStream(out));
        if (gzip) os = new GZIPOutputStream(os, 65536);
        TarOutputStream tos = new TarOutputStream(os);
        try {
            addTar(tos, src, src.getName(), out, 0, skipped);
            tos.finish();
        } finally {
            tos.close();
        }
    }

    /** Copies exactly size bytes. A file that became shorter while it was read is filled with zeros. */
    private static void copyExactly(InputStream in, OutputStream out, long size) throws IOException {
        byte[] buf = new byte[65536];
        long left = size;
        while (left > 0) {
            int n = in.read(buf, 0, (int) Math.min(buf.length, left));
            if (n < 0) break;
            out.write(buf, 0, n);
            left -= n;
        }
        if (left > 0) {
            Arrays.fill(buf, (byte) 0);
            while (left > 0) {
                int n = (int) Math.min(buf.length, left);
                out.write(buf, 0, n);
                left -= n;
            }
        }
    }

    private static void addTar(TarOutputStream tos, File f, String name, File skip, int depth, int[] skipped)
            throws IOException {
        if (f.equals(skip)) return;
        if (f.isDirectory()) {
            if (depth > 64 || Util.isSymlink(f)) {
                skipped[0]++;
                return;
            }
            tos.putDirectory(name, f.lastModified(), 0755);
            File[] kids = f.listFiles();
            if (kids == null) {
                skipped[0]++;
            } else {
                for (File k : kids) addTar(tos, k, name + "/" + k.getName(), skip, depth + 1, skipped);
            }
        } else {
            InputStream in;
            try {
                in = new FileInputStream(f);
            } catch (IOException ex) {
                Logger.log("tar: cannot read " + f, ex);
                skipped[0]++;
                return;
            }
            try {
                long size = f.length();
                tos.putFile(name, size, f.lastModified(), f.canExecute() ? 0755 : 0644);
                copyExactly(in, tos, size);
                tos.closeEntry();
            } finally {
                in.close();
            }
        }
    }
}
