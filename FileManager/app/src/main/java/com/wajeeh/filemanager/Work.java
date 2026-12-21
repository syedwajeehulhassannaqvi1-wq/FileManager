package com.wajeeh.filemanager;

import android.app.Activity;
import android.app.AlertDialog;
import android.widget.Toast;

/** Runs a slow job (zip, extract, delete) in the background with a "please wait" dialog. */
public class Work {

    public interface Job {
        /** Returns a message to show when finished (or null). */
        String run() throws Exception;
    }

    public static void run(final Activity a, String message, final Job job, final Runnable done) {
        final AlertDialog dlg = new AlertDialog.Builder(a).setMessage(message).setCancelable(false).create();
        dlg.show();
        new Thread(new Runnable() {
            @Override
            public void run() {
                String result;
                try {
                    result = job.run();
                } catch (Throwable t) {
                    Logger.log("Job failed", t);
                    result = "Failed: " + t.getMessage();
                }
                final String r = result;
                a.runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            dlg.dismiss();
                        } catch (Throwable ignored) {
                        }
                        if (r != null) Toast.makeText(a, r, Toast.LENGTH_LONG).show();
                        if (done != null) done.run();
                    }
                });
            }
        }).start();
    }
}
