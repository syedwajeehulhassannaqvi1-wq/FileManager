package com.wajeeh.filemanager;

import com.wajeeh.fmarchive.ZipAesWriter;
import com.wajeeh.fmarchive.ZipPlainWriter;
import com.wajeeh.fmarchive.ZipPasswordException;
import com.wajeeh.fmarchive.ZipReader;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.util.Locale;

public final class ArchiveUtil {
    private ArchiveUtil() {
    }

    public static class PasswordNeededException extends IOException {
        public final boolean wrong;

        public PasswordNeededException(boolean wrong) {
            super(wrong ? "Wrong password" : "This archive needs a password");
            this.wrong = wrong;
        }
    }

    public static final String K_ZIP = "zip";
    private static final String[] SUFFIXES = {
            ".zip", ".cbz"
    };

    public static String kind(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        if (n.endsWith(".zip") || n.endsWith(".cbz")) return K_ZIP;
        return null;
    }

    public static boolean isArchive(File f) {
        return f != null && f.isFile() && kind(f.getName()) != null;
    }

    public static String baseName(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        for (String s : SUFFIXES) {
            if (n.endsWith(s) && name.length() > s.length()) return name.substring(0, name.length() - s.length());
        }
        return name.length() == 0 ? "extracted" : name;
    }

    public static final int SKIP = 0, OVERWRITE = 1, KEEP_BOTH = 2;

    public interface Resolver {
        int resolve(File existing);
    }

    public static class Result {
        public int files, dirs, failed, renamed, skipped, existing, overwritten;
        public String firstError;
        public String note;
        Resolver resolver;
        boolean justSkippedExisting;
        File source;

        Progress progress;
        boolean byBytes;
        long expected, boundary;
        final java.util.Map<String, File> dirMap = new java.util.HashMap<String, File>();
        String lastDirKey;
        byte[] buf;

        void begin(String name, long size) {
            if (progress == null) return;
            progress.setItem(name);
            if (byBytes) boundary = expected + Math.max(size, 0) + 1;
        }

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
            if (skipped > 0) {
                sb.append("\n").append(skipped).append(" item(s) were skipped: entries that cannot be saved.");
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
            progress.setTotal(archive.length());
        }
        extractZip(archive, outDir, password, r);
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
                r.dirMap.put(ks, d);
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

    private static File saveEntry(File outDir, String name, long time, InputStream in, Result r)
            throws PasswordNeededException {
        for (int attempt = 0; attempt < 2; attempt++) {
            File t = place(outDir, name, false, r, attempt == 1);
            if (t == null) {
                if (!r.justSkippedExisting) r.skipped++;
                r.justSkippedExisting = false;
                return null;
            }
            boolean replacing = t.exists();
            File w = replacing ? new File(t.getParentFile(), ".fm-part-" + System.nanoTime()) : t;
            OutputStream os;
            try {
                os = new FileOutputStream(w);
            } catch (IOException e) {
                if (replacing) r.overwritten--;
                if (attempt == 0) continue;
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
                    }
                    w.delete();
                    if (replacing) r.overwritten--;
                }
            }
            if (time > 0) t.setLastModified(time);
            r.files++;
            return t;
        }
        return null;
    }

    private static void extractZip(File archive, File outDir, String password, Result r) throws IOException {
        ZipReader zr = null;
        try {
            zr = new ZipReader(archive);
        } catch (IOException e) {
            zr = null;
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
                    r.fail(e.name, ex);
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

    public static void zipMany(java.util.List<File> srcs, File out) throws IOException {
        zipMany(srcs, out, null, new int[1]);
    }

    public static void zipMany(java.util.List<File> srcs, File out, int[] skipped) throws IOException {
        zipMany(srcs, out, null, skipped);
    }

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

    private static String freeEntryName(File f, java.util.Set<String> used) {
        String name = f.getName();
        int dot = f.isDirectory() ? -1 : name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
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
                in = new FileInputStream(f);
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
}
