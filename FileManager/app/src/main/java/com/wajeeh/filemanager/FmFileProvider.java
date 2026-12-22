package com.wajeeh.filemanager;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * Our own file provider. It gives other apps (share / open with) a content:// address for a file,
 * so no outside library is needed. Address form: content://[package].provider/root/[full path].
 */
public class FmFileProvider extends ContentProvider {

    /** Makes a content address for a file. */
    public static Uri getUriForFile(Context c, File f) {
        String path;
        try {
            path = f.getCanonicalPath();
        } catch (java.io.IOException e) {
            path = f.getAbsolutePath();
        }
        return new Uri.Builder().scheme("content")
                .authority(c.getPackageName() + ".provider")
                .appendPath("root")
                .appendPath(path.startsWith("/") ? path.substring(1) : path)
                .build();
    }

    private File fileFor(Uri uri) throws FileNotFoundException {
        java.util.List<String> seg = uri.getPathSegments();
        if (seg.size() < 2 || !"root".equals(seg.get(0))) throw new FileNotFoundException("Bad address");
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i < seg.size(); i++) sb.append('/').append(seg.get(i));
        try {
            File f = new File(sb.toString()).getCanonicalFile();
            if (!f.exists()) throw new FileNotFoundException("No file");
            return f;
        } catch (java.io.IOException e) {
            throw new FileNotFoundException("Bad path");
        }
    }

    @Override public boolean onCreate() { return true; }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        File f;
        try {
            f = fileFor(uri);
        } catch (FileNotFoundException e) {
            return null;
        }
        if (projection == null) projection = new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        String[] cols = new String[projection.length];
        Object[] vals = new Object[projection.length];
        int n = 0;
        for (String p : projection) {
            if (OpenableColumns.DISPLAY_NAME.equals(p)) { cols[n] = p; vals[n++] = f.getName(); }
            else if (OpenableColumns.SIZE.equals(p)) { cols[n] = p; vals[n++] = f.length(); }
        }
        String[] c2 = new String[n];
        Object[] v2 = new Object[n];
        System.arraycopy(cols, 0, c2, 0, n);
        System.arraycopy(vals, 0, v2, 0, n);
        MatrixCursor mc = new MatrixCursor(c2, 1);
        mc.addRow(v2);
        return mc;
    }

    @Override
    public String getType(Uri uri) {
        try {
            String name = fileFor(uri).getName();
            int i = name.lastIndexOf('.');
            if (i >= 0) {
                String m = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substring(i + 1).toLowerCase());
                if (m != null) return m;
            }
        } catch (FileNotFoundException e) {
        }
        return "application/octet-stream";
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        // reading is always allowed for an address we handed out; writing only if the person's choice
        // gave the other app WRITE permission for exactly this address (e.g. an editor opened with "Open document")
        if (mode != null && !mode.equals("r")) {
            int uid = android.os.Binder.getCallingUid();
            if (uid != android.os.Process.myUid()
                    && getContext().checkUriPermission(uri, android.os.Binder.getCallingPid(), uid,
                    android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                throw new SecurityException("Read only");
            }
            File f = fileFor(uri);
            Util.changeStamp = System.currentTimeMillis();
            return ParcelFileDescriptor.open(f, ParcelFileDescriptor.parseMode(mode));
        }
        return ParcelFileDescriptor.open(fileFor(uri), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String selection, String[] selectionArgs) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) { throw new UnsupportedOperationException(); }
}
