package com.wajeeh.filemanager;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;

final class ExternalSave {
    static final String EXTRA_FROM_EXTERNAL = "from_external";
    static final String EXTRA_NAME = "name";

    private ExternalSave() {
    }

    static void askOnExit(final Activity a, final Uri src, final String name, final Runnable proceed) {
        if (src == null) {
            proceed.run();
            return;
        }
        final String shown = name == null || name.length() == 0 ? "this file" : name;
        new AlertDialog.Builder(a)
                .setTitle("Save this file?")
                .setMessage(shown + "\n\nThis file was opened from another app. Save a copy in a folder "
                        + "of your choice before closing? The original file is not changed.")
                .setPositiveButton("Save", Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        startSave(a, src, name);
                        proceed.run();
                    }
                }))
                .setNegativeButton("Don't save", Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        proceed.run();
                    }
                }))
                .setNeutralButton("Cancel", null)
                .show();
    }

    static void startSave(Activity a, Uri src, String name) {
        Intent i = new Intent(a, SaveActivity.class);
        i.setData(src);
        i.putExtra(EXTRA_NAME, name);
        i.setClipData(ClipData.newRawUri("", src));
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        a.startActivity(i);
    }
}
