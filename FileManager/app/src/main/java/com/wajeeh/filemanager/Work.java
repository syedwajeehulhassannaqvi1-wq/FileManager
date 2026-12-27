package com.wajeeh.filemanager;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

/** Runs a slow job (zip, extract, copy, delete) in the background, with a "please wait" or a percentage dialog. */
public class Work {

    public interface Job {
        /** Returns a message to show when finished (or null). */
        String run() throws Exception;
    }

    /** A job that reports how far it is: it calls p.setTotal(), p.add() ... and p.finish() when really complete. */
    public interface ProgressJob {
        /** Returns a message to show when finished (or null). */
        String run(Progress p) throws Exception;
    }

    /** Writes to the logs whether a job worked, going by the message it gave. */
    private static void note(String section, String what, long began, String result) {
        if (result != null && result.matches("(?is).*(failed|could not|cannot|not enough).*")) {
            DetailLog.failed(section, what, began, result);
        } else {
            DetailLog.worked(section, what, began);
        }
    }

    public static void run(final Activity a, final String message, final Job job, final Runnable done) {
        final String section = DetailLog.sectionFor(a);
        final long began = DetailLog.begin(section, message);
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
                note(section, message, began, r);
                a.runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            dlg.dismiss();
                        } catch (Throwable ignored) {
                        }
                        if (r != null) DetailLog.toast(section, a, r, Toast.LENGTH_LONG).show();
                        if (done != null) done.run();
                    }
                });
            }
        }).start();
    }

    /** A job that is over before this many milliseconds never shows a dialog at all (no flashing "loading"). */
    private static final long SHOW_DELAY_MS = 250;

    /**
     * Runs the job in the background and shows its real progress: a bar and "1%", "2%" ... "100%".
     * The dialog only appears if the job takes longer than a moment. When the job reached 100% really
     * (it called p.finish()), the dialog says "Completed successfully" for holdMs milliseconds before it closes.
     * Must be called on the main thread.
     */
    public static void runProgress(final Activity a, final String title, final int holdMs,
                                   final ProgressJob job, final Runnable done) {
        final String section = DetailLog.sectionFor(a);
        final long began = DetailLog.begin(section, title);
        final Ui ui = new Ui(a, title);
        final Progress progress = new Progress(new Progress.Listener() {
            @Override public void changed(final int percent, final String item) {
                ui.handler.post(new Runnable() {
                    @Override public void run() { ui.onChanged(percent, item); }
                });
            }

            @Override public void hold(final boolean on) {
                ui.handler.post(new Runnable() {
                    @Override public void run() { ui.onHold(on); }
                });
            }
        });
        ui.handler.postDelayed(ui.showLater, SHOW_DELAY_MS);
        new Thread(new Runnable() {
            @Override
            public void run() {
                String result;
                boolean ok = true;
                try {
                    result = job.run(progress);
                } catch (Throwable t) {
                    Logger.log("Job failed", t);
                    result = "Failed: " + t.getMessage();
                    ok = false;
                }
                final String r = result;
                note(section, title, began, ok ? r : "Failed: " + r);
                final boolean reached = ok && progress.isFinished();
                ui.handler.post(new Runnable() {
                    @Override public void run() { ui.end(r, reached, holdMs, done); }
                });
            }
        }).start();
    }

    /** The dialog. Everything in here runs on the main thread. */
    private static final class Ui {
        final Activity a;
        final String title;
        final Handler handler = new Handler(Looper.getMainLooper());
        AlertDialog dlg;
        TextView itemView, percentView;
        ProgressBar bar;
        int percent;
        String item = "";
        int holds;
        boolean wanted;      // the short delay is over: the dialog may be shown
        boolean finished;
        int lastBucket = 0;

        final Runnable showLater = new Runnable() {
            @Override public void run() {
                wanted = true;
                showNow();
            }
        };

        Ui(Activity a, String title) {
            this.a = a;
            this.title = title;
        }

        private void build() {
            AlertDialog.Builder b = new AlertDialog.Builder(a);
            Context c = b.getContext();   // views made with the dialog's own theme: text is readable in light and dark
            float d = c.getResources().getDisplayMetrics().density;
            int pad = (int) (20 * d);
            LinearLayout box = new LinearLayout(c);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(pad, pad / 2, pad, pad / 2);

            itemView = new TextView(c);
            itemView.setSingleLine(true);
            itemView.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            itemView.setText(title + "...");
            box.addView(itemView, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            bar = new ProgressBar(c, null, android.R.attr.progressBarStyleHorizontal);
            bar.setIndeterminate(false);
            bar.setMax(100);
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            bp.topMargin = (int) (12 * d);
            box.addView(bar, bp);

            percentView = new TextView(c);
            percentView.setGravity(Gravity.CENTER_HORIZONTAL);
            percentView.setTextSize(20);
            percentView.setTypeface(Typeface.DEFAULT_BOLD);
            LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            pp.topMargin = (int) (8 * d);
            box.addView(percentView, pp);

            dlg = b.setTitle(title).setView(box).setCancelable(false).create();
        }

        void showNow() {
            if (finished || holds > 0 || !wanted || a.isFinishing()) return;
            try {
                if (dlg == null) build();
                dlg.show();   // also makes a hidden dialog visible again
                refresh();
            } catch (Throwable t) {
                Logger.log("progress dialog failed", t);
            }
        }

        void refresh() {
            if (dlg == null) return;
            bar.setProgress(percent);
            percentView.setText(percent + "%");
            itemView.setText(item.length() > 0 ? item : title + "...");
            int bucket = percent / 10;   // spoken for screen readers only every 10%, not on every step
            if (bucket != lastBucket) {
                lastBucket = bucket;
                if (bucket > 0) bar.announceForAccessibility(percent + " percent");
            }
        }

        void onChanged(int p, String it) {
            if (finished) return;
            percent = p;
            item = it == null ? "" : it;
            if (dlg != null && holds == 0) refresh();
        }

        void onHold(boolean on) {
            holds += on ? 1 : -1;
            if (holds < 0) holds = 0;
            if (holds > 0) {
                if (dlg != null) {
                    try {
                        dlg.hide();
                    } catch (Throwable ignored) {
                    }
                }
            } else {
                showNow();
            }
        }

        void end(final String result, boolean reached, int holdMs, final Runnable done) {
            finished = true;
            handler.removeCallbacks(showLater);
            final Runnable close = new Runnable() {
                @Override public void run() {
                    try {
                        if (dlg != null) dlg.dismiss();
                    } catch (Throwable ignored) {
                    }
                    if (result != null) DetailLog.toast(DetailLog.FILES, a, result, Toast.LENGTH_LONG).show();
                    if (done != null) done.run();
                }
            };
            if (reached && holdMs > 0 && dlg != null && dlg.isShowing() && holds == 0 && !a.isFinishing()) {
                bar.setProgress(100);
                percentView.setText("100%");
                itemView.setText("Completed successfully");
                bar.announceForAccessibility("100 percent. Completed successfully");
                handler.postDelayed(close, holdMs);
            } else {
                close.run();
            }
        }
    }
}
