package com.wajeeh.filemanager;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.DialogInterface;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/** Other apps can share files (or text) to File Manager with "Share": they are saved in the Download folder. */
public class ReceiveActivity extends Activity {

    private final List<Uri> uris = new ArrayList<Uri>();
    private String sharedText;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent in = getIntent();
        Logger.log("Receive: " + in.getAction() + " type " + in.getType());

        if (!hasAccess()) {
            Toast.makeText(this, "Please allow All files access for File Manager, then share again",
                    Toast.LENGTH_LONG).show();
            startActivity(new Intent(this, MainActivity.class));
            finish();
            return;
        }

        try {
            Uri one = in.getParcelableExtra(Intent.EXTRA_STREAM);
            if (one != null) uris.add(one);
            ArrayList<Uri> many = in.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (many != null) {
                for (Uri u : many) if (u != null && !uris.contains(u)) uris.add(u);
            }
            ClipData cd = in.getClipData();
            if (cd != null) {
                for (int i = 0; i < cd.getItemCount(); i++) {
                    Uri u = cd.getItemAt(i).getUri();
                    if (u != null && !uris.contains(u)) uris.add(u);
                }
            }
            if (uris.isEmpty()) {
                CharSequence t = in.getCharSequenceExtra(Intent.EXTRA_TEXT);
                if (t != null && t.length() > 0) sharedText = t.toString();
            }
        } catch (Throwable t) {
            Logger.log("Receive read error", t);
        }

        if (uris.isEmpty() && sharedText == null) {
            Toast.makeText(this, "Nothing to save", Toast.LENGTH_LONG).show();
            finish();
            return;
        }

        String what = sharedText != null ? "the shared text"
                : (uris.size() == 1 ? "1 file" : uris.size() + " files");
        new AlertDialog.Builder(this)
                .setTitle("Save in File Manager")
                .setMessage("Save " + what + " in the Download folder?")
                .setPositiveButton("Save", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        save();
                    }
                })
                .setNegativeButton("Cancel", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        finish();
                    }
                })
                .setOnCancelListener(new DialogInterface.OnCancelListener() {
                    @Override public void onCancel(DialogInterface d) {
                        finish();
                    }
                })
                .show();
    }

    private boolean hasAccess() {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        if (Build.VERSION.SDK_INT >= 23) {
            return checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE)
                    == android.content.pm.PackageManager.PERMISSION_GRANTED;
        }
        return true;
    }

    private void save() {
        final File dir = Util.downloadsDir();
        final int[] ok = new int[1];
        Work.run(this, "Saving, please wait...", new Work.Job() {
            @Override public String run() throws Exception {
                dir.mkdirs();
                String err = null;
                if (sharedText != null) {
                    File out = Util.uniqueFile(dir, "Shared text.txt");
                    FileOutputStream fo = new FileOutputStream(out);
                    try {
                        fo.write(sharedText.getBytes("UTF-8"));
                    } finally {
                        fo.close();
                    }
                    ok[0] = 1;
                } else {
                    for (Uri u : uris) {
                        try {
                            copy(u, dir);
                            ok[0]++;
                        } catch (Exception e) {
                            Logger.log("Receive copy failed " + u, e);
                            if (err == null) err = e.getMessage();
                        }
                    }
                }
                Util.changeStamp = System.currentTimeMillis();
                int total = sharedText != null ? 1 : uris.size();
                return "Saved " + ok[0] + " of " + total + " in the Download folder"
                        + (err == null ? "" : ". First problem: " + err);
            }
        }, new Runnable() {
            @Override public void run() {
                if (ok[0] > 0) {
                    Intent i = new Intent(ReceiveActivity.this, BrowserActivity.class);
                    i.putExtra("path", dir.getAbsolutePath());
                    i.putExtra("title", "Download");
                    startActivity(i);
                }
                finish();
            }
        });
    }

    private void copy(Uri u, File dir) throws IOException {
        String name = null;
        String mime = getContentResolver().getType(u);
        Cursor c = null;
        try {
            c = getContentResolver().query(u, null, null, null, null);
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) name = c.getString(idx);
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) c.close();
        }
        if (name == null || name.length() == 0) name = u.getLastPathSegment() == null ? "file" : u.getLastPathSegment();
        name = name.replaceAll("[\\\\/:*?\"<>|]", "_");
        if (Util.ext(name).length() == 0 && mime != null) {
            String e = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime);
            if (e != null) name = name + "." + e;
        }
        InputStream in = getContentResolver().openInputStream(u);
        if (in == null) throw new IOException("Cannot read " + name);
        File out = Util.uniqueFile(dir, name);
        FileOutputStream fo = new FileOutputStream(out);
        boolean done = false;
        try {
            Util.copyStream(in, fo);
            done = true;
        } finally {
            try {
                in.close();
            } catch (Throwable ignored) {
            }
            fo.close();
            if (!done) out.delete();
        }
    }
}
