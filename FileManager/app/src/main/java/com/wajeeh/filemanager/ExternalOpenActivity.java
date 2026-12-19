package com.wajeeh.filemanager;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

/**
 * Lets other apps (and the phone's "Open with" list) use this File Manager:
 * opens folders in the folder browser, and PDF / text / Word / picture files in our own viewers.
 */
public class ExternalOpenActivity extends Activity {

    private File result;
    private String inType;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent in = getIntent();
        Uri data = in.getData();
        String type = in.getType();
        inType = type;
        Logger.log("External open: " + data + " type " + type);

        if (!hasAccess()) {
            Toast.makeText(this, "Please allow All files access for File Manager, then try again",
                    Toast.LENGTH_LONG).show();
            startActivity(new Intent(this, MainActivity.class));
            finish();
            return;
        }

        String act = in.getAction();
        if ("android.intent.action.VIEW_DOWNLOADS".equals(act)) {
            Intent d = new Intent(this, BrowserActivity.class);
            d.putExtra("path", Util.downloadsDir().getAbsolutePath());
            d.putExtra("title", "Download");
            startActivity(d);
            finish();
            return;
        }
        boolean browse = "android.provider.action.BROWSE".equals(act);

        boolean folderType = browse || type != null && (type.equals("resource/folder")
                || type.equals("vnd.android.document/directory") || type.equals("inode/directory"));
        File local = data == null ? null : localFile(data);

        if (folderType || (local != null && local.isDirectory())) {
            File dir = (local != null && local.isDirectory()) ? local : Util.internalRoot();
            Intent i = new Intent(this, BrowserActivity.class);
            i.putExtra("path", dir.getAbsolutePath());
            i.putExtra("title", dir.equals(Util.internalRoot()) ? "Internal Storage" : dir.getName());
            startActivity(i);
            finish();
            return;
        }

        if (data == null) {
            Toast.makeText(this, "No file to open", Toast.LENGTH_LONG).show();
            finish();
            return;
        }

        if (local != null) {
            if (!openLocal(local, false)) finish();
            return;
        }

        // a file from another app (content address): copy it first, then open the copy
        final Uri u = data;
        final String mime = type;
        Work.run(this, "Opening the file, please wait...", new Work.Job() {
            @Override public String run() throws Exception {
                result = copyToCache(u, mime);
                return null;
            }
        }, new Runnable() {
            @Override public void run() {
                if (result != null) {
                    if (!openLocal(result, true)) finish();
                } else {
                    Toast.makeText(ExternalOpenActivity.this, "Cannot open this file", Toast.LENGTH_LONG).show();
                    finish();
                }
            }
        });
    }

    private boolean hasAccess() {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        if (Build.VERSION.SDK_INT >= 23) {
            return checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE)
                    == PackageManager.PERMISSION_GRANTED;
        }
        return true;
    }

    /** Only files our own screens can show; everything else is refused so we never loop back to ourselves. */
    private boolean openLocal(File f, boolean fromCache) {
        if (f.isDirectory()) {
            Intent i = new Intent(this, BrowserActivity.class);
            i.putExtra("path", f.getAbsolutePath());
            i.putExtra("title", f.getName());
            startActivity(i);
            return false;
        }
        if (ArchiveUtil.isArchive(f)) {
            // archives: ask how to extract; the activity stays alive until the person has chosen
            File dest = fromCache ? Util.downloadsDir() : f.getParentFile();
            FileOps.archiveChoice(this, f, dest, new FileOps.ExtractDone() {
                @Override public void done(File outDir) {
                    if (outDir != null) {
                        Intent i = new Intent(ExternalOpenActivity.this, BrowserActivity.class);
                        i.putExtra("path", outDir.getAbsolutePath());
                        i.putExtra("title", outDir.getName());
                        startActivity(i);
                    }
                    finish();
                }
            });
            return true;
        }
        if (Util.isAudio(f) || Util.isVideo(f)) {
            Util.playFile(this, f);
        } else if (Util.ext(f.getName()).equals("pdf") || Util.isViewableText(f) || Util.isDocument(f)
                || Util.isImage(f)) {
            Util.openFile(this, f);
        } else if (inType != null && inType.startsWith("text/")) {
            Util.openTextViewer(this, f);   // a text file whose name has no known ending
        } else {
            Toast.makeText(this, "This file type cannot be opened here", Toast.LENGTH_LONG).show();
        }
        return false;
    }

    private File localFile(Uri u) {
        try {
            if ("file".equals(u.getScheme()) && u.getPath() != null) {
                File f = new File(u.getPath());
                return f.exists() ? f : null;
            }
            if ("content".equals(u.getScheme())) {
                String auth = u.getAuthority();
                String id = null;
                if ("com.android.externalstorage.documents".equals(auth)) {
                    if (DocumentsContract.isDocumentUri(this, u)) id = DocumentsContract.getDocumentId(u);
                    else id = DocumentsContract.getTreeDocumentId(u);
                } else if ("com.android.providers.downloads.documents".equals(auth)
                        && DocumentsContract.isDocumentUri(this, u)) {
                    String d = DocumentsContract.getDocumentId(u);
                    if (d != null && d.startsWith("raw:")) {
                        File f = new File(d.substring(4));
                        return f.exists() ? f : null;
                    }
                }
                if (id != null) {
                    int c = id.indexOf(':');
                    String vol = c < 0 ? id : id.substring(0, c);
                    String rel = c < 0 ? "" : id.substring(c + 1);
                    File base = vol.equals("primary") ? Util.internalRoot() : new File("/storage/" + vol);
                    File f = rel.length() == 0 ? base : new File(base, rel);
                    return f.exists() ? f : null;
                }
            }
        } catch (Throwable t) {
            Logger.log("localFile error for " + u, t);
        }
        return null;
    }

    private File copyToCache(Uri u, String mime) throws Exception {
        String name = null;
        Cursor c = getContentResolver().query(u, null, null, null, null);
        if (c != null) {
            try {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0 && c.moveToFirst()) name = c.getString(idx);
            } finally {
                c.close();
            }
        }
        if (name == null || name.length() == 0) name = "file";
        name = name.replaceAll("[\\\\/:*?\"<>|]", "_");
        if (Util.ext(name).length() == 0 && mime != null) {
            String e = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime);
            if (e != null) name = name + "." + e;
        }
        File dir = new File(getCacheDir(), "opened");
        if (!dir.exists()) dir.mkdirs();
        File out = Util.uniqueFile(dir, name);
        InputStream in = getContentResolver().openInputStream(u);
        if (in == null) return null;
        FileOutputStream fo = new FileOutputStream(out);
        try {
            Util.copyStream(in, fo);
        } finally {
            try {
                in.close();
            } catch (Throwable ignored) {
            }
            fo.close();
        }
        return out;
    }
}
