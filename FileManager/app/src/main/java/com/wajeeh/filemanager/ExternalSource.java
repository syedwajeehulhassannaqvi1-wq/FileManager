package com.wajeeh.filemanager;

import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import java.io.ByteArrayOutputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;

/**
 * Helpers for files that another app opens in this File Manager ("Open with"). Such a file is read
 * straight from its content address: nothing is copied to the device, so nothing is left behind
 * when the screen is closed.
 */
final class ExternalSource {

    private ExternalSource() {
    }

    /** Reads the whole file into memory (for the PDF library). Refuses files bigger than max bytes. */
    static byte[] readAll(ContentResolver r, Uri u, long max) throws IOException {
        InputStream in = r.openInputStream(u);
        if (in == null) throw new FileNotFoundException("The other app did not give the file");
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            long total = 0;
            int n;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > max) throw new IOException("This file is too big to open here");
                bo.write(buf, 0, n);
            }
            return bo.toByteArray();
        } finally {
            try {
                in.close();
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * Removes the temporary files that "Open with" can leave behind (archive copies, unlocked PDF copies,
     * document text). Only files older than olderThanMs are removed, so a file that is just being made is safe.
     */
    static void cleanTemp(android.content.Context c, long olderThanMs) {
        try {
            long now = System.currentTimeMillis();
            java.io.File cache = c.getCacheDir();
            for (String d : new String[]{"opened", "documents"}) {
                java.io.File[] list = new java.io.File(cache, d).listFiles();
                if (list == null) continue;
                for (java.io.File f : list) {
                    if (f.isFile() && now - f.lastModified() >= olderThanMs) f.delete();
                }
            }
            java.io.File[] top = cache.listFiles();
            if (top != null) {
                for (java.io.File f : top) {
                    String n = f.getName();
                    if (f.isFile() && (n.startsWith("pdf_open_") || n.startsWith("pdf_src_"))
                            && now - f.lastModified() >= olderThanMs) f.delete();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** Size in bytes as told by the other app, or -1. */
    static long sizeOf(ContentResolver r, Uri u) {
        Cursor c = null;
        try {
            c = r.query(u, new String[]{OpenableColumns.SIZE}, null, null, null);
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.SIZE);
                if (idx >= 0 && !c.isNull(idx)) return c.getLong(idx);
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) c.close();
        }
        return -1;
    }
}
