package com.wajeeh.filemanager;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;

/**
 * "Save" for files that another app opened in this File Manager ("Open with").
 *
 * When the person presses Back on such a file, askOnExit() asks whether to keep a copy. "Save" opens
 * SaveActivity, where the person chooses Internal Storage or the Memory Card and a folder. The file of the
 * other app is only read, never changed or moved.
 */
final class ExternalSave {

    /** Intent extra: this screen shows a file that was opened from another app. */
    static final String EXTRA_FROM_EXTERNAL = "from_external";
    /** Intent extra: the name of that file. */
    static final String EXTRA_NAME = "name";

    private ExternalSave() {
    }

    /**
     * Asks "Save this file?". proceed runs when the screen should close (after Save was started, or
     * after "Don't save"). Nothing happens on Cancel: the file stays open and keeps playing.
     */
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
                .setPositiveButton("Save", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        startSave(a, src, name);
                        proceed.run();
                    }
                })
                .setNegativeButton("Don't save", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        proceed.run();
                    }
                })
                .setNeutralButton("Cancel", null)
                .show();
    }

    /** Opens the screen where the person chooses the storage and the folder. */
    static void startSave(Activity a, Uri src, String name) {
        Intent i = new Intent(a, SaveActivity.class);
        i.setData(src);
        i.putExtra(EXTRA_NAME, name);
        i.setClipData(ClipData.newRawUri("", src));           // passes the read permission of the other app on
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        a.startActivity(i);
    }
}
