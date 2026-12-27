package com.wajeeh.filemanager;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.ClipData;
import android.content.ComponentName;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.view.View;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.concurrent.atomic.AtomicBoolean;

/** Auto Trim: makes the 90 second parts, lists them and shares them in order. */
public class AutoTrimActivity extends Activity {

    static final String PREFS = "auto_trim";
    private static final String[] SIZE_LABELS = {"30 parts at a time", "10 parts at a time",
            "1 part at a time (works with every app)", "All parts at once"};
    private static final int[] SIZES = {30, 10, 1, 0};

    private final ArrayList<File> parts = new ArrayList<File>();
    private final AtomicBoolean cancel = new AtomicBoolean(false);
    private SharedPreferences prefs;
    private File folder;
    private Uri source;
    private String name;
    private boolean video, working;
    private TextView status;
    private Button cancelBtn, shareBtn, restartBtn, appBtn, againBtn;
    private TextView sizeLabel;
    private Spinner sizeSpinner;
    private ArrayAdapter<String> adapter;
    private AlertDialog question;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setTitle("Auto Trim");
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        source = getIntent().getData();
        video = getIntent().getBooleanExtra("video", false);
        if (source == null) {
            finish();
            return;
        }
        name = getIntent().getStringExtra("name");
        if (name == null) name = "media";
        buildUi();

        String old = prefs.getString(sourceKey(), null);
        if (old != null && new File(old).isDirectory()) {
            status.setText("Parts of this file were already made.");
            showParts(new File(old));
        } else {
            startSplit();
        }
    }

    private void buildUi() {
        int pad = (int) (12 * getResources().getDisplayMetrics().density);
        ListView list = new ListView(this);
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.VERTICAL);
        head.setPadding(pad, pad, pad, pad);
        TextView title = new TextView(this);
        title.setText("Auto Trim: parts of 90 seconds");
        title.setTextSize(20);
        Util.setHeading(title);
        head.addView(title);
        status = new TextView(this);
        status.setTextSize(16);
        status.setPadding(0, pad, 0, pad);
        head.addView(status);
        cancelBtn = button(head, "Cancel", new View.OnClickListener() {
            @Override public void onClick(View v) { askCancel(); }
        });
        shareBtn = button(head, "Share", new View.OnClickListener() {
            @Override public void onClick(View v) { share(); }
        });
        sizeLabel = new TextView(this);
        sizeLabel.setText("How many parts to send in one share");
        sizeLabel.setTextSize(16);
        head.addView(sizeLabel);
        sizeSpinner = new Spinner(this);
        sizeSpinner.setId(View.generateViewId());
        sizeLabel.setLabelFor(sizeSpinner.getId());
        ArrayAdapter<String> a = new ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, SIZE_LABELS);
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        sizeSpinner.setAdapter(a);
        sizeSpinner.setSelection(prefs.getInt("size", 0));
        sizeSpinner.setOnItemSelectedListener(Tap.w(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                prefs.edit().putInt("size", pos).apply();
                updateShareButton();
            }

            @Override public void onNothingSelected(AdapterView<?> p) {
            }
        }));
        head.addView(sizeSpinner);
        restartBtn = button(head, "Start sharing again from Part 1", new View.OnClickListener() {
            @Override public void onClick(View v) {
                prefs.edit().remove("next:" + key()).remove("to:" + key()).apply();
                forgetApp();
                updateShareButton();
                say("Sharing starts from Part 1");
            }
        });
        appBtn = button(head, "Choose another app for the next share", new View.OnClickListener() {
            @Override public void onClick(View v) {
                forgetApp();
                say("You will be asked to choose the app");
            }
        });
        againBtn = button(head, "Make the parts again", new View.OnClickListener() {
            @Override public void onClick(View v) { startSplit(); }
        });
        list.setItemsCanFocus(true);
        list.addHeaderView(head, null, false);
        adapter = new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, new ArrayList<String>());
        list.setAdapter(adapter);
        list.setOnItemClickListener(Tap.w(new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> p, View v, int pos, long id) {
                int i = pos - 1;   // the header is row 0
                if (i >= 0 && i < parts.size()) Util.playFile(AutoTrimActivity.this, parts.get(i));
            }
        }));
        setContentView(list);
    }

    private void forgetApp() {
        prefs.edit().remove("app:" + key() + "|" + Intent.ACTION_SEND)
                .remove("app:" + key() + "|" + Intent.ACTION_SEND_MULTIPLE).apply();
    }

    private Button button(LinearLayout parent, String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(18);
        b.setOnClickListener(Tap.w(l));
        parent.addView(b, new LinearLayout.LayoutParams(-1, -2));
        return b;
    }

    private void mode(boolean busy) {
        working = busy;
        cancelBtn.setVisibility(busy ? View.VISIBLE : View.GONE);
        int v = busy ? View.GONE : View.VISIBLE;
        for (View x : new View[]{shareBtn, restartBtn, appBtn, againBtn, sizeLabel, sizeSpinner}) x.setVisibility(v);
    }

    private void stopped() {
        mode(true);
        working = false;
        cancelBtn.setVisibility(View.GONE);
        againBtn.setVisibility(View.VISIBLE);
    }

    private void say(String text) {
        DetailLog.add(DetailLog.TRIM, text);
        status.setText(text);
        status.announceForAccessibility(text);
    }

    private long sourceSize() {
        if ("file".equals(source.getScheme())) return new File(source.getPath()).length();
        try {
            Cursor c = getContentResolver().query(source, new String[]{OpenableColumns.SIZE}, null, null, null);
            if (c != null) {
                try {
                    if (c.moveToFirst()) return c.getLong(0);
                } finally {
                    c.close();
                }
            }
        } catch (Throwable t) {
            Logger.log("Auto Trim: size unknown", t);
        }
        return 0;
    }

    private String sourceKey() {
        long stamp = "file".equals(source.getScheme()) ? new File(source.getPath()).lastModified() : 0;
        return "src3:" + source + "|" + sourceSize() + "|" + stamp;
    }

    private String key() {
        return folder == null ? "" : folder.getAbsolutePath();
    }

    private static File freeName(File parent, String name) {
        File f = new File(parent, name);
        for (int n = 1; f.exists(); n++) f = new File(parent, name + " (" + n + ")");
        return f;
    }

    private void startSplit() {
        DetailLog.add(DetailLog.TRIM, "Auto Trim started: " + name);
        int dot = name.lastIndexOf('.');
        String b = (dot > 0 ? name.substring(0, dot) : name).replaceAll("[\\\\/:*?\"<>|]", "_");
        if (b.length() > 60) b = b.substring(0, 60);
        final String base = b;
        File studio = new File(Util.internalRoot(), "Media Studio");
        studio.mkdirs();
        final File target = freeName(studio, base + " - Auto Trim");
        final File temp = freeName(studio, "." + base + ".tmp");
        long need = sourceSize();
        if (need > 0 && studio.getUsableSpace() > 0 && studio.getUsableSpace() < need + need / 2) {
            say("Not enough free space. About " + Util.humanSize(need) + " is needed.");
            stopped();
            return;
        }
        if (!temp.mkdirs()) {
            say("The folder for the parts could not be created. Please check the file access permission.");
            stopped();
            return;
        }
        parts.clear();
        adapter.clear();
        cancel.set(false);
        mode(true);
        say("Splitting the file, please wait. Exact 90 second video parts can take a long time. "
                + "Keep the phone charged.");
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        KeepAliveService.begin(this, "autotrim", "Auto Trim: " + name, false, AutoTrimActivity.class,
                new Runnable() {
                    @Override public void run() {
                        cancel.set(true);
                    }
                });
        new Thread(new Runnable() {
            @Override public void run() {
                final long began = DetailLog.begin(DetailLog.TRIM, "Auto Trim " + target.getName());
                Throwable error = null;
                String told = null;
                try {
                    MediaSplitter splitter = new MediaSplitter(getApplicationContext(), source, temp, base, cancel,
                            new MediaSplitter.Progress() {
                                private int quarter = 0;

                                @Override public void onProgress(final int p) {
                                    runOnUiThread(new Runnable() {
                                        @Override public void run() {
                                            status.setText("Splitting, " + p + " percent done");
                                            if (p / 25 > quarter) {
                                                quarter = p / 25;
                                                status.announceForAccessibility(p + " percent done");
                                            }
                                        }
                                    });
                                }
                            });
                    splitter.split(video);
                    told = splitter.note;
                    if (cancel.get()) throw new InterruptedException();
                    if (!temp.renameTo(target)) throw new java.io.IOException("The parts could not be saved");
                } catch (Throwable t) {
                    error = t;
                    Util.deleteRecursive(temp);
                }
                final Throwable e = error;
                final String note = told;
                if (cancel.get()) DetailLog.cancelled(DetailLog.TRIM, "Auto Trim", began);
                else if (e != null) DetailLog.failed(DetailLog.TRIM, "Auto Trim", began, String.valueOf(e));
                else DetailLog.worked(DetailLog.TRIM, "Auto Trim", began);
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        KeepAliveService.end(getApplicationContext(), "autotrim");
                        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                        working = false;
                        if (isFinishing() || isDestroyed()) return;
                        cancelBtn.setVisibility(View.GONE);
                        if (e != null) {
                            Logger.log("Auto Trim failed", e);
                            againBtn.setVisibility(View.VISIBLE);
                            say(cancel.get() ? "Cancelled" : "Auto Trim failed: " + e.getMessage());
                            return;
                        }
                        prefs.edit().putString(sourceKey(), target.getAbsolutePath()).apply();
                        status.setText("");
                        showParts(target);
                        say("Ready: " + parts.size() + " parts" + (note == null ? "" : ". " + note));
                    }
                });
            }
        }).start();
    }

    private void showParts(File dir) {
        folder = dir;
        parts.clear();
        File[] fs = dir.listFiles();
        if (fs != null) for (File f : fs) if (SplitPlan.partNumber(f.getName()) > 0) parts.add(f);
        File[] sorted = parts.toArray(new File[0]);
        Arrays.sort(sorted, new Comparator<File>() {
            @Override public int compare(File a, File b) {
                return SplitPlan.partNumber(a.getName()) - SplitPlan.partNumber(b.getName());
            }
        });
        parts.clear();
        parts.addAll(Arrays.asList(sorted));
        adapter.clear();
        for (int i = 0; i < parts.size(); i++) {
            adapter.add("Part " + (i + 1) + " of " + parts.size() + ", " + Util.humanSize(parts.get(i).length())
                    + ". Tap to play");
            Util.scanPath(this, parts.get(i).getAbsolutePath());
        }
        readLengths(new ArrayList<File>(parts));
        mode(false);
        if (parts.isEmpty()) say("No parts found. Press Make the parts again.");
        else if (status.length() == 0) status.setText(parts.size() + " parts, saved in " + dir.getName());
        updateShareButton();
    }

    /** Adds the length of every part to its row, so it can be checked without playing it. */
    private void readLengths(final ArrayList<File> list) {
        new Thread(new Runnable() {
            @Override public void run() {
                final ArrayList<String> rows = new ArrayList<String>();
                for (int i = 0; i < list.size(); i++) {
                    String length = "";
                    android.media.MediaMetadataRetriever r = new android.media.MediaMetadataRetriever();
                    try {
                        r.setDataSource(list.get(i).getAbsolutePath());
                        long ms = Long.parseLong(r.extractMetadata(
                                android.media.MediaMetadataRetriever.METADATA_KEY_DURATION));
                        length = ", length " + (ms < 1000 ? ms + " milliseconds" : SplitPlan.clock((ms + 50) * 1000L));
                    } catch (Throwable t) {
                        Logger.log("Part length unknown", t);
                    } finally {
                        try {
                            r.release();
                        } catch (Throwable ignored) {
                            // nothing to do
                        }
                    }
                    rows.add("Part " + (i + 1) + " of " + list.size() + length + ", "
                            + Util.humanSize(list.get(i).length()) + ". Tap to play");
                }
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (!list.equals(parts)) return;
                        adapter.setNotifyOnChange(false);
                        adapter.clear();
                        adapter.addAll(rows);
                        adapter.notifyDataSetChanged();
                    }
                });
            }
        }).start();
    }

    private int size() {
        return SIZES[Math.max(0, Math.min(SIZES.length - 1, sizeSpinner.getSelectedItemPosition()))];
    }

    private void updateShareButton() {
        int next = prefs.getInt("next:" + key(), 0);
        if (parts.isEmpty()) shareBtn.setText("Share");
        else if (next >= parts.size()) shareBtn.setText("Share: all " + parts.size() + " parts were sent");
        else {
            int end = SplitPlan.batchEnd(next, size(), parts.size());
            shareBtn.setText(end == next + 1 ? "Share Part " + end + " of " + parts.size()
                    : "Share Parts " + (next + 1) + " to " + end + " of " + parts.size());
        }
    }

    private void share() {
        DetailLog.add(DetailLog.TRIM, "Auto Trim share pressed: " + name);
        int next = prefs.getInt("next:" + key(), 0);
        if (parts.isEmpty()) return;
        if (next >= parts.size()) {
            say("All parts were already sent. Press Start sharing again from Part 1 to send them again.");
            return;
        }
        int end = SplitPlan.batchEnd(next, size(), parts.size());
        ArrayList<Uri> uris = new ArrayList<Uri>();
        ArrayList<String> types = new ArrayList<String>();
        ClipData clip = null;
        for (int i = next; i < end; i++) {
            File f = parts.get(i);
            if (!f.isFile()) {
                say("Part " + (i + 1) + " is missing. Press Make the parts again.");
                return;
            }
            Uri u = FmFileProvider.getUriForFile(this, f);
            uris.add(u);
            String n = f.getName();
            types.add(n.endsWith(".mp4") ? "video/mp4" : n.endsWith(".mp3") ? "audio/mpeg"
                    : n.endsWith(".m4a") ? "audio/mp4" : n.endsWith(".wav") ? "audio/x-wav"
                    : n.endsWith(".ogg") ? "audio/ogg" : (video ? "video/webm" : "audio/webm"));
            if (clip == null) clip = ClipData.newRawUri("Parts", u);
            else clip.addItem(new ClipData.Item(u));
        }
        Intent i = new Intent(uris.size() == 1 ? Intent.ACTION_SEND : Intent.ACTION_SEND_MULTIPLE);
        i.setType(ShareMime.common(types));
        if (uris.size() == 1) i.putExtra(Intent.EXTRA_STREAM, uris.get(0));
        else i.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
        i.setClipData(clip);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);

        prefs.edit().putInt("to:" + key(), end).apply();
        String appKey = "app:" + key() + "|" + i.getAction();
        String app = prefs.getString(appKey, null);
        if (app != null) {
            try {
                startActivity(new Intent(i).setComponent(ComponentName.unflattenFromString(app)));
                return;
            } catch (Throwable t) {
                Logger.log("Auto Trim: the chosen app cannot be opened directly", t);
                prefs.edit().remove(appKey).apply();
            }
        }
        try {
            Intent told = new Intent(this, ShareChosenReceiver.class).putExtra("key", key() + "|" + i.getAction());
            int flags = PendingIntent.FLAG_UPDATE_CURRENT
                    | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            PendingIntent p = PendingIntent.getBroadcast(this, (key() + i.getAction()).hashCode(), told, flags);
            Intent chooser = Intent.createChooser(i, "Share parts in order", p.getIntentSender());
            chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(chooser);
        } catch (Throwable t) {
            Logger.log("Auto Trim share error", t);
            prefs.edit().remove("to:" + key()).apply();
            say("These parts could not be shared. Try fewer parts at a time.");
        }
    }

    /** Back from the other app: only the person knows if the parts were really sent. */
    @Override
    protected void onResume() {
        super.onResume();
        if (folder == null || working || (question != null && question.isShowing())) return;
        final int next = prefs.getInt("next:" + key(), 0);
        final int to = prefs.getInt("to:" + key(), 0);
        if (to <= next) return;
        String which = to == next + 1 ? "Part " + to : "Parts " + (next + 1) + " to " + to;
        question = new AlertDialog.Builder(this)
                .setTitle("Was " + which + " sent?")
                .setMessage("Answer Yes only if the other app really sent it. Then the next part follows. "
                        + "Answer No to send the same again.")
                .setCancelable(false)
                .setPositiveButton("Yes, sent", Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        prefs.edit().putInt("next:" + key(), to).remove("to:" + key()).apply();
                        updateShareButton();
                        if (to >= parts.size()) say("All " + parts.size() + " parts were sent in order");
                        else share();
                    }
                }))
                .setNegativeButton("No", Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        prefs.edit().remove("to:" + key()).apply();
                        updateShareButton();
                        say("Nothing was marked as sent");
                    }
                }))
                .show();
    }

    private void askCancel() {
        new AlertDialog.Builder(this).setTitle("Stop splitting?")
                .setPositiveButton("Stop", Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        cancel.set(true);
                        say("Stopping");
                    }
                }))
                .setNegativeButton("Continue", null)
                .show();
    }

    @Override
    public void onBackPressed() {
        if (working) askCancel();
        else super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        if (working && isFinishing()) cancel.set(true);
        super.onDestroy();
    }

    @Override
    public void finish() {
        if (working) DetailLog.toast(DetailLog.TRIM, this, "Auto Trim stopped", Toast.LENGTH_SHORT).show();
        cancel.set(true);
        super.finish();
    }
}
