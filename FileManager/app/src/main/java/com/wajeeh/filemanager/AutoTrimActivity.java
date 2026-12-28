package com.wajeeh.filemanager;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.OpenableColumns;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import com.wajeeh.fmedit.MediaTranscoder;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Auto Trim: the person chooses the length of a part (minutes, seconds, milliseconds, alone or together),
 * the file is cut into such parts, and the parts are sent in order, each with its own optional caption.
 */
public class AutoTrimActivity extends Activity {

    static final String PREFS = "auto_trim";
    private static final String[] SIZE_LABELS = {"1 part at a time (works with every app)",
            "10 parts at a time", "30 parts at a time", "All parts at once"};
    private static final int[] SIZES = {1, 10, 30, 0};

    private final ArrayList<File> parts = new ArrayList<File>();
    private ArrayList<String> lengths = new ArrayList<String>();
    private AtomicBoolean cancel = new AtomicBoolean(false);
    private SharedPreferences prefs;
    private File folder;
    private Uri source;
    private String name;
    private boolean video, working;
    /** The length of the file as its header says, for the calculation shown before cutting. 0 = unknown. */
    private long headerUs;

    private TextView status;
    private ProgressBar bar;
    private Button cancelBtn;

    private ScrollView setup;
    private Button unitsBtn, okBtn, backBtn;
    private final boolean[] chosen = new boolean[3];
    private final TextView[] unitLabels = new TextView[3];
    private final EditText[] unitBoxes = new EditText[3];
    private TextView calculation;

    private ListView list;
    private Button sendBtn, captionBtn, restartBtn, appBtn, changeBtn;
    private Spinner sizeSpinner;
    private android.widget.CheckBox exactBox;
    private ArrayAdapter<String> adapter;

    private AlertDialog question;

    // progress of the running work
    private long planTotalUs, planPartUs;
    private int planParts, currentPart, percent;
    private long lastSpoken;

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
        readHeaderLength();

        String old = prefs.getString(sourceKey(), null);
        if (old != null && new File(old).isDirectory()) {
            status.setText("Parts of this file were already made.");
            showParts(new File(old));
        } else {
            showSetup();
        }
    }

    // ------------------------------------------------------------------ building the screen

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private TextView text(LinearLayout parent, String words, int size) {
        TextView t = new TextView(this);
        t.setText(words);
        t.setTextSize(size);
        t.setPadding(0, dp(6), 0, dp(6));
        parent.addView(t, new LinearLayout.LayoutParams(-1, -2));
        return t;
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

    private void buildUi() {
        int pad = dp(12);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.VERTICAL);
        top.setPadding(pad, pad, pad, 0);
        TextView title = text(top, "Auto Trim", 20);
        Util.setHeading(title);
        status = text(top, "", 16);
        bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setContentDescription("Progress");
        top.addView(bar, new LinearLayout.LayoutParams(-1, -2));
        cancelBtn = button(top, "Cancel", new View.OnClickListener() {
            @Override public void onClick(View v) { askCancel(); }
        });
        root.addView(top, new LinearLayout.LayoutParams(-1, -2));

        FrameLayout body = new FrameLayout(this);
        body.addView(buildSetup(pad), new FrameLayout.LayoutParams(-1, -1));
        body.addView(buildList(pad), new FrameLayout.LayoutParams(-1, -1));
        root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
        busy(false);
    }

    private View buildSetup(int pad) {
        setup = new ScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, 0, pad, pad);
        setup.addView(box);

        Util.setHeading(text(box, "Length of each part", 18));
        // a combo box in which more than one unit can be chosen
        unitsBtn = button(box, "", new View.OnClickListener() {
            @Override public void onClick(View v) { chooseUnits(); }
        });
        unitsBtn.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName("android.widget.Spinner");
            }
        });

        String[] defaults = {"1", "90", "500"};
        for (int u = 0; u < 3; u++) {
            chosen[u] = prefs.getBoolean("unit" + u, u == SplitPlan.SECOND);
            unitLabels[u] = text(box, SplitPlan.UNIT_NAMES[u] + " value, " + SplitPlan.UNIT_MIN[u] + " to "
                    + SplitPlan.UNIT_MAX[u], 16);
            EditText e = new EditText(this);
            e.setId(View.generateViewId());
            e.setInputType(InputType.TYPE_CLASS_NUMBER);
            e.setSingleLine(true);
            e.setText(prefs.getString("value" + u, defaults[u]));
            e.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
                @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
                @Override public void afterTextChanged(Editable s) { updateCalculation(); }
            });
            unitLabels[u].setLabelFor(e.getId());
            box.addView(e, new LinearLayout.LayoutParams(-1, -2));
            unitBoxes[u] = e;
        }
        calculation = text(box, "", 16);
        {
            exactBox = new android.widget.CheckBox(this);
            Tap.box(exactBox);
            exactBox.setText(video
                    ? "Exact length. The video is saved again, which takes longer"
                    : "Exact length. Parts are saved as WAV, which makes bigger files");
            exactBox.setTextSize(16);
            exactBox.setChecked(prefs.getBoolean(video ? "exactVideo" : "exact", true));
            box.addView(exactBox, new LinearLayout.LayoutParams(-1, -2));
        }
        text(box, "WAV sound and videos that are saved again are cut at the exact time. With Exact length off, copied MP3, M4A and similar "
                + "sound is cut between two sound frames, a few hundredths of a second at most from the exact time.", 14);
        okBtn = button(box, "OK", new View.OnClickListener() {
            @Override public void onClick(View v) { ok(); }
        });
        backBtn = button(box, "Back to the parts that are already made", new View.OnClickListener() {
            @Override public void onClick(View v) { showList(); }
        });
        showUnits();
        return setup;
    }

    private View buildList(int pad) {
        list = new ListView(this);
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.VERTICAL);
        head.setPadding(pad, 0, pad, pad);
        sendBtn = button(head, "Send", new View.OnClickListener() {
            @Override public void onClick(View v) { send(); }
        });
        captionBtn = button(head, "Captions for the parts (optional)", new View.OnClickListener() {
            @Override public void onClick(View v) { showCaptions(0); }
        });
        TextView sizeLabel = text(head, "How many parts to send in one share. Parts with captions are always sent "
                + "one at a time", 16);
        sizeSpinner = new Spinner(this);
        sizeSpinner.setId(View.generateViewId());
        sizeLabel.setLabelFor(sizeSpinner.getId());
        ArrayAdapter<String> a = new ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, SIZE_LABELS);
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        sizeSpinner.setAdapter(a);
        sizeSpinner.setSelection(prefs.getInt("size2", 0));
        sizeSpinner.setOnItemSelectedListener(Tap.w(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                prefs.edit().putInt("size2", pos).apply();
                updateSendButton();
            }

            @Override public void onNothingSelected(AdapterView<?> p) {
            }
        }));
        head.addView(sizeSpinner);
        restartBtn = button(head, "Start sending again from Part 1", new View.OnClickListener() {
            @Override public void onClick(View v) {
                prefs.edit().remove("next:" + key()).remove("to:" + key()).apply();
                forgetApp();
                updateSendButton();
                say("Sending starts from Part 1");
            }
        });
        appBtn = button(head, "Choose another app for the next share", new View.OnClickListener() {
            @Override public void onClick(View v) {
                forgetApp();
                say("You will be asked to choose the app");
            }
        });
        changeBtn = button(head, "Change the time and make the parts again", new View.OnClickListener() {
            @Override public void onClick(View v) {
                status.setText("");
                showSetup();
            }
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
        return list;
    }

    private void showSetup() {
        setup.setVisibility(View.VISIBLE);
        list.setVisibility(View.GONE);
        backBtn.setVisibility(parts.isEmpty() ? View.GONE : View.VISIBLE);
        updateCalculation();
    }

    private void showList() {
        setup.setVisibility(View.GONE);
        list.setVisibility(View.VISIBLE);
    }

    private void busy(boolean on) {
        working = on;
        cancelBtn.setVisibility(on ? View.VISIBLE : View.GONE);
        bar.setVisibility(on ? View.VISIBLE : View.GONE);
        if (on) {
            setup.setVisibility(View.GONE);
            list.setVisibility(View.GONE);
        }
    }

    private void say(String text) {
        DetailLog.add(DetailLog.TRIM, text);
        status.setText(text);
        status.announceForAccessibility(text);
    }

    // ------------------------------------------------------------------ the time settings

    private void chooseUnits() {
        final boolean[] now = chosen.clone();
        new AlertDialog.Builder(this).setTitle("Time units. Choose one, two or all three")
                .setMultiChoiceItems(SplitPlan.UNIT_NAMES, now, new DialogInterface.OnMultiChoiceClickListener() {
                    @Override public void onClick(DialogInterface d, int which, boolean on) {
                        now[which] = on;
                    }
                })
                .setPositiveButton("OK", Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        if (!now[0] && !now[1] && !now[2]) {
                            say("Choose at least one unit");
                            return;
                        }
                        System.arraycopy(now, 0, chosen, 0, 3);
                        showUnits();
                        updateCalculation();
                    }
                }))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void showUnits() {
        StringBuilder b = new StringBuilder();
        for (int u = 0; u < 3; u++) {
            int v = chosen[u] ? View.VISIBLE : View.GONE;
            unitLabels[u].setVisibility(v);
            unitBoxes[u].setVisibility(v);
            if (chosen[u]) b.append(b.length() > 0 ? ", " : "").append(SplitPlan.UNIT_NAMES[u]);
        }
        unitsBtn.setText("Time units: " + b + ". Tap to choose");
    }

    /** The chosen length of one part, or -1 when a chosen box holds no allowed number. */
    private long partLength() {
        long[] v = new long[3];
        for (int u = 0; u < 3; u++) {
            if (!chosen[u]) continue;
            v[u] = SplitPlan.unitValue(u, unitBoxes[u].getText().toString());
            if (v[u] < 0) return -1;
        }
        return SplitPlan.partLengthUs(v[0], v[1], v[2]);
    }

    private void updateCalculation() {
        if (calculation == null) return;
        long part = partLength();
        if (part < 0) calculation.setText("Write a number inside the limits in every box.");
        else if (headerUs <= 0) calculation.setText("Each part: " + SplitPlan.words(part) + ".");
        else calculation.setText(SplitPlan.calculation(SplitPlan.snap(headerUs, part), part)
                    + " The exact numbers are worked out again while cutting.");
    }

    private void readHeaderLength() {
        new Thread(new Runnable() {
            @Override public void run() {
                long us = 0;
                android.media.MediaMetadataRetriever r = new android.media.MediaMetadataRetriever();
                try {
                    r.setDataSource(getApplicationContext(), source);
                    us = Long.parseLong(r.extractMetadata(
                            android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)) * 1000L;
                } catch (Throwable t) {
                    Logger.log("Auto Trim: length unknown before cutting", t);
                } finally {
                    try {
                        r.release();
                    } catch (Throwable ignored) {
                        // nothing to do
                    }
                }
                final long found = us;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        headerUs = found;
                        updateCalculation();
                    }
                });
            }
        }).start();
    }

    private void wrong(View box, String message) {
        say(message);
        box.requestFocus();
        box.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED);
    }

    private void ok() {
        for (int u = 0; u < 3; u++) {
            if (chosen[u] && SplitPlan.unitValue(u, unitBoxes[u].getText().toString()) < 0) {
                wrong(unitBoxes[u], SplitPlan.UNIT_NAMES[u] + " must be a number from " + SplitPlan.UNIT_MIN[u]
                        + " to " + SplitPlan.UNIT_MAX[u]);
                return;
            }
        }
        long part = partLength();
        View first = unitsBtn;
        for (int u = 2; u >= 0; u--) if (chosen[u]) first = unitBoxes[u];
        if (part < SplitPlan.MIN_PART_US) {
            wrong(first, "A part must be at least 100 milliseconds long");
            return;
        }
        if (headerUs > 0 && part >= headerUs) {
            wrong(first, "The file is only " + SplitPlan.words(headerUs) + " long. Choose a shorter time.");
            return;
        }
        if (headerUs > 0 && headerUs / part >= SplitPlan.MAX_PARTS) {
            wrong(first, "This would make more than " + SplitPlan.MAX_PARTS + " parts. Choose a longer time.");
            return;
        }
        SharedPreferences.Editor e = prefs.edit();
        for (int u = 0; u < 3; u++) {
            e.putBoolean("unit" + u, chosen[u]);
            e.putString("value" + u, unitBoxes[u].getText().toString().trim());
        }
        if (exactBox != null) e.putBoolean(video ? "exactVideo" : "exact", exactBox.isChecked());
        e.apply();
        android.view.inputmethod.InputMethodManager keys =
                (android.view.inputmethod.InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (keys != null) keys.hideSoftInputFromWindow(okBtn.getWindowToken(), 0);
        startSplit(part);
    }

    // ------------------------------------------------------------------ cutting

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

    private void startSplit(final long partUs) {
        DetailLog.add(DetailLog.TRIM, "Auto Trim started: " + name + ", parts of " + SplitPlan.words(partUs));
        long[] values = new long[3];
        for (int u = 0; u < 3; u++) {
            if (chosen[u]) values[u] = SplitPlan.unitValue(u, unitBoxes[u].getText().toString());
        }
        DetailLog.add(DetailLog.TRIM, "Auto Trim time selection (" + (video ? "video" : "audio") + "): "
                + SplitPlan.selection(chosen, values) + ". Requested length of each part: "
                + SplitPlan.breakdown(partUs));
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
            return;
        }
        if (!temp.mkdirs()) {
            say("The folder for the parts could not be created. Please check the file access permission.");
            return;
        }
        final AtomicBoolean stop = new AtomicBoolean(false);
        cancel = stop;
        planParts = 0;
        currentPart = 0;
        percent = 0;
        lastSpoken = 0;
        bar.setProgress(0);
        busy(true);
        say("Splitting the file, please wait. Videos that must be saved again can take a long time. "
                + "Keep the phone charged.");
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        keepAlive("Auto Trim: " + name);
        new Thread(new Runnable() {
            @Override public void run() {
                final long began = DetailLog.begin(DetailLog.TRIM, "Auto Trim " + target.getName());
                Throwable error = null;
                String told = null;
                try {
                    MediaSplitter splitter = new MediaSplitter(getApplicationContext(), source, temp, base, stop,
                            partUs, progressFor(stop));
                    splitter.exact = exactBox != null && exactBox.isChecked();
                    splitter.split(video);
                    told = splitter.note;
                    if (stop.get()) throw new InterruptedException();
                    String[] made = temp.list();
                    if (made == null || made.length == 0) throw new java.io.IOException("No part was made");
                    if (!temp.renameTo(target)) throw new java.io.IOException("The parts could not be saved");
                } catch (Throwable t) {
                    error = t;
                    Util.deleteRecursive(temp);
                }
                final Throwable e = error;
                final String note = told;
                if (stop.get()) DetailLog.cancelled(DetailLog.TRIM, "Auto Trim", began);
                else if (e != null) DetailLog.failed(DetailLog.TRIM, "Auto Trim", began, String.valueOf(e));
                else {
                    DetailLog.worked(DetailLog.TRIM, "Auto Trim", began);
                    logMadeLengths(target);
                }
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        KeepAliveService.end(getApplicationContext(), "autotrim");
                        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                        busy(false);
                        if (isFinishing() || isDestroyed()) return;
                        if (question != null) question.dismiss();
                        if (e != null) {
                            Logger.log("Auto Trim failed", e);
                            showSetup();
                            say(stop.get() ? "Cancelled" : "Auto Trim failed: " + e.getMessage());
                            return;
                        }
                        prefs.edit().putString(sourceKey(), target.getAbsolutePath()).apply();
                        status.setText("");
                        showParts(target);
                        say("Ready: " + parts.size() + " parts" + (note == null ? "" : ". " + note));
                        sendBtn.requestFocus();
                    }
                });
            }
        }).start();
    }

    private void keepAlive(String label) {
        final AtomicBoolean stop = cancel;
        KeepAliveService.begin(this, "autotrim", label, false, AutoTrimActivity.class, new Runnable() {
            @Override public void run() {
                stop.set(true);
            }
        });
    }

    /** What the cutting thread reports, shown on the screen. */
    private MediaSplitter.Progress progressFor(final AtomicBoolean stop) {
        return new MediaSplitter.Progress() {
            @Override public void onPlan(final long totalUs, final long partUs) {
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        planTotalUs = totalUs;
                        planPartUs = partUs;
                        planParts = (int) (SplitPlan.fullParts(totalUs, partUs)
                                + (SplitPlan.restUs(totalUs, partUs) > 0 ? 1 : 0));
                        say(SplitPlan.calculation(totalUs, partUs));
                    }
                });
            }

            @Override public void onPart(final int number) {
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        currentPart = number;
                        showProgress(stop);
                    }
                });
            }

            @Override public void onProgress(final int p) {
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        percent = p;
                        showProgress(stop);
                    }
                });
            }

            @Override public boolean keepRest(long restUs) throws MediaTranscoder.CancelledException {
                return askRest(restUs, stop);
            }
        };
    }

    /** Writes to the log how long each saved part really is, as read from the file itself. */
    private static void logMadeLengths(File dir) {
        File[] made = dir.listFiles();
        if (made == null || !DetailLog.isEnabled()) return;
        java.util.Arrays.sort(made);
        for (File f : made) {
            if (SplitPlan.partNumber(f.getName()) <= 0) continue;
            android.media.MediaMetadataRetriever r = new android.media.MediaMetadataRetriever();
            try {
                r.setDataSource(f.getAbsolutePath());
                long ms = Long.parseLong(r.extractMetadata(
                        android.media.MediaMetadataRetriever.METADATA_KEY_DURATION));
                DetailLog.add(DetailLog.TRIM, "Auto Trim made " + f.getName() + ": actual length "
                        + SplitPlan.breakdown(ms * 1000L)
                        + " (length written in the file; it can include the encoder's silent samples that are not played)");
            } catch (Throwable t) {
                Logger.log("Auto Trim: length of a made part unknown: " + f.getName(), t);
            } finally {
                try {
                    r.release();
                } catch (Throwable ignored) {
                    // nothing to do
                }
            }
        }
    }

    private void showProgress(AtomicBoolean stop) {
        bar.setProgress(percent);
        if (stop.get() || currentPart == 0 || !working) return;
        int all = Math.max(planParts, currentPart);
        String text = "Processing Part " + currentPart + " of " + all + ". " + (currentPart - 1) + " made, "
                + (all - currentPart + 1) + " remaining. " + percent + " percent";
        status.setText(text);
        bar.setContentDescription(text);
        // spoken and written to the notification every few seconds, so a screen reader is not flooded
        long now = SystemClock.elapsedRealtime();
        if (now - lastSpoken >= 4000) {
            lastSpoken = now;
            status.announceForAccessibility(text);
            keepAlive("Auto Trim: Part " + currentPart + " of " + all + ", " + percent + " percent");
        }
    }

    /** Runs on the cutting thread: all full parts are ready, the person decides about the rest. */
    private boolean askRest(final long restUs, final AtomicBoolean stop) throws MediaTranscoder.CancelledException {
        final CountDownLatch answered = new CountDownLatch(1);
        final boolean[] make = {false};
        runOnUiThread(new Runnable() {
            @Override public void run() {
                if (stop.get() || isFinishing() || isDestroyed()) return;
                long full = SplitPlan.fullParts(planTotalUs, planPartUs);
                String left = SplitPlan.words(restUs);
                say(full + " full parts are made. " + left + " is left over. Waiting for your answer.");
                keepAlive("Auto Trim is waiting for your answer about the last part");
                question = new AlertDialog.Builder(AutoTrimActivity.this)
                        .setTitle("Make the last remaining part?")
                        .setMessage("All " + full + " full parts of " + SplitPlan.words(planPartUs)
                                + " are made. At the end " + left + " is left over. Make it as one more "
                                + (video ? "video" : "audio") + " part, or leave it out?")
                        .setCancelable(false)
                        .setPositiveButton("Make it", Tap.w(new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface d, int w) {
                                make[0] = true;
                                say("Making the last part");
                                answered.countDown();
                            }
                        }))
                        .setNegativeButton("Leave it out", Tap.w(new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface d, int w) {
                                planParts = (int) full;
                                say("The last " + left + " are left out. Your original file is not changed.");
                                answered.countDown();
                            }
                        }))
                        .show();
            }
        });
        try {
            while (!answered.await(200, TimeUnit.MILLISECONDS)) {
                if (stop.get()) throw new MediaTranscoder.CancelledException();
                if (isDestroyed()) return true;   // nobody can be asked: keep the rest, never lose it
            }
        } catch (InterruptedException e) {
            throw new MediaTranscoder.CancelledException();
        }
        return make[0];
    }

    // ------------------------------------------------------------------ the parts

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
        lengths = new ArrayList<String>();
        for (File f : parts) Util.scanPath(this, f.getAbsolutePath());
        showRows();
        readLengths(new ArrayList<File>(parts));
        showList();
        if (parts.isEmpty()) say("No parts found. Press Change the time and make the parts again.");
        else if (status.length() == 0) status.setText(parts.size() + " parts, saved in " + dir.getName());
        updateSendButton();
    }

    private void showRows() {
        ArrayList<String> rows = new ArrayList<String>();
        for (int i = 0; i < parts.size(); i++) {
            rows.add("Part " + (i + 1) + " of " + parts.size() + (i < lengths.size() ? lengths.get(i) : "") + ", "
                    + Util.humanSize(parts.get(i).length())
                    + (caption(i).length() > 0 ? ", caption saved" : "") + ". Tap to play");
        }
        adapter.setNotifyOnChange(false);
        adapter.clear();
        adapter.addAll(rows);
        adapter.notifyDataSetChanged();
    }

    /** Adds the length of every part to its row, so it can be checked without playing it. */
    private void readLengths(final ArrayList<File> list) {
        new Thread(new Runnable() {
            @Override public void run() {
                final ArrayList<String> found = new ArrayList<String>();
                for (int i = 0; i < list.size(); i++) {
                    String length = "";
                    android.media.MediaMetadataRetriever r = new android.media.MediaMetadataRetriever();
                    try {
                        r.setDataSource(list.get(i).getAbsolutePath());
                        long ms = Long.parseLong(r.extractMetadata(
                                android.media.MediaMetadataRetriever.METADATA_KEY_DURATION));
                        length = ", length " + SplitPlan.words(ms * 1000L);
                    } catch (Throwable t) {
                        Logger.log("Part length unknown", t);
                    } finally {
                        try {
                            r.release();
                        } catch (Throwable ignored) {
                            // nothing to do
                        }
                    }
                    found.add(length);
                }
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (!list.equals(parts)) return;
                        lengths = found;
                        showRows();
                    }
                });
            }
        }).start();
    }

    // ------------------------------------------------------------------ captions

    private String captionKey(int i) {
        return "cap:" + key() + "/" + parts.get(i).getName();
    }

    private String caption(int i) {
        return prefs.getString(captionKey(i), "");
    }

    private boolean anyCaption(int from) {
        for (int i = from; i < parts.size(); i++) if (caption(i).length() > 0) return true;
        return false;
    }

    /** One row for every part; a row opens the box for that part's caption. */
    private void showCaptions(int at) {
        if (parts.isEmpty()) return;
        String[] rows = new String[parts.size()];
        for (int i = 0; i < rows.length; i++) {
            String c = caption(i);
            rows[i] = "Part " + (i + 1) + (c.length() == 0 ? ", no caption" : ", caption: " + c);
        }
        // no Tap wrapper on the rows: typed text must never reach the logs
        question = new AlertDialog.Builder(this)
                .setTitle("Captions. Tap a part to write its caption")
                .setItems(rows, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        editCaption(which);
                    }
                })
                .setPositiveButton("Send now", Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { sendNow(); }
                }))
                .setNegativeButton("Close", null)
                .show();
        question.getListView().setSelection(at);
    }

    private void editCaption(final int i) {
        DetailLog.add(DetailLog.TRIM, "Caption box opened for Part " + (i + 1));
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(8), dp(16), 0);
        TextView label = text(box, "Caption for Part " + (i + 1), 16);
        final EditText e = new EditText(this);
        e.setId(View.generateViewId());
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        e.setText(caption(i));
        e.setSelection(e.length());
        label.setLabelFor(e.getId());
        box.addView(e, new LinearLayout.LayoutParams(-1, -2));
        question = new AlertDialog.Builder(this)
                .setTitle("Part " + (i + 1) + " of " + parts.size())
                .setView(box)
                .setPositiveButton("Save", Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        String c = e.getText().toString().trim();
                        if (c.length() == 0) prefs.edit().remove(captionKey(i)).apply();
                        else prefs.edit().putString(captionKey(i), c).apply();
                        showRows();
                        updateSendButton();
                        say(c.length() == 0 ? "Part " + (i + 1) + " has no caption"
                                : "Caption of Part " + (i + 1) + " saved");
                        showCaptions(i);
                    }
                }))
                .setNegativeButton("Cancel", Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { showCaptions(i); }
                }))
                .create();
        question.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        question.show();
    }

    // ------------------------------------------------------------------ sending, in order

    private int next() {
        return prefs.getInt("next:" + key(), 0);
    }

    /** How many parts go in the next share. Each app shows only one text per share, so captions go one by one. */
    private int size() {
        if (anyCaption(next())) return 1;
        return SIZES[Math.max(0, Math.min(SIZES.length - 1, sizeSpinner.getSelectedItemPosition()))];
    }

    private void updateSendButton() {
        int next = next();
        if (parts.isEmpty()) sendBtn.setText("Send");
        else if (next >= parts.size()) sendBtn.setText("Send: all " + parts.size() + " parts were sent");
        else {
            int end = SplitPlan.batchEnd(next, size(), parts.size());
            sendBtn.setText(end == next + 1 ? "Send Part " + end + " of " + parts.size()
                    : "Send Parts " + (next + 1) + " to " + end + " of " + parts.size());
        }
    }

    private void send() {
        DetailLog.add(DetailLog.TRIM, "Auto Trim send pressed: " + name);
        if (parts.isEmpty()) return;
        if (next() >= parts.size()) {
            say("All parts were already sent. Press Start sending again from Part 1 to send them again.");
            return;
        }
        if (next() > 0) {
            share();
            return;
        }
        question = new AlertDialog.Builder(this)
                .setTitle("Captions")
                .setMessage("A caption for each part is optional."
                        + (anyCaption(0) ? " Your saved captions will be sent with their parts." : ""))
                .setPositiveButton("Send now", Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { sendNow(); }
                }))
                .setNeutralButton("Write captions", Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { showCaptions(0); }
                }))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void sendNow() {
        if (next() >= parts.size()) {
            say("All parts were already sent. Press Start sending again from Part 1 to send them again.");
            return;
        }
        // a new round starts with the list of apps
        if (next() == 0) forgetApp();
        share();
    }

    private void forgetApp() {
        prefs.edit().remove("app:" + key() + "|" + Intent.ACTION_SEND)
                .remove("app:" + key() + "|" + Intent.ACTION_SEND_MULTIPLE).apply();
    }

    private void share() {
        int next = next();
        if (parts.isEmpty() || next >= parts.size()) return;
        int end = SplitPlan.batchEnd(next, size(), parts.size());
        ArrayList<Uri> uris = new ArrayList<Uri>();
        ArrayList<String> types = new ArrayList<String>();
        ClipData clip = null;
        for (int i = next; i < end; i++) {
            File f = parts.get(i);
            // never skip over a missing part: the order must stay as it is
            if (!f.isFile()) {
                say("Part " + (i + 1) + " is missing. Make the parts again.");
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
        String words = uris.size() == 1 ? caption(next) : "";
        if (words.length() > 0) {
            i.putExtra(Intent.EXTRA_TEXT, words);
            // some apps drop the text that comes with a sound or video file: it can then be pasted
            ClipboardManager board = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (board != null) board.setPrimaryClip(ClipData.newPlainText("Caption", words));
            DetailLog.toast(DetailLog.TRIM, this, "Caption of Part " + (next + 1)
                    + " copied. If the app does not show it, paste it.", Toast.LENGTH_LONG).show();
        }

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
            Intent chooser = Intent.createChooser(i, "Send parts in order", p.getIntentSender());
            chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(chooser);
        } catch (Throwable t) {
            Logger.log("Auto Trim share error", t);
            prefs.edit().remove("to:" + key()).apply();
            say("These parts could not be sent. Try fewer parts at a time.");
        }
    }

    /** Back from the other app: only the person knows if the parts were really sent. */
    @Override
    protected void onResume() {
        super.onResume();
        if (folder == null || working || (question != null && question.isShowing())) return;
        final int next = next();
        final int to = prefs.getInt("to:" + key(), 0);
        if (to <= next || to > parts.size()) return;
        String which = to == next + 1 ? "Part " + to : "Parts " + (next + 1) + " to " + to;
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle("Was " + which + " sent?")
                .setMessage("Answer Yes only if the other app really sent it. "
                        + (to < parts.size() ? "Then Part " + (to + 1) + " follows. " : "These are the last. ")
                        + "Answer Not sent to keep the same for the next try.")
                .setCancelable(false)
                .setPositiveButton(to < parts.size() ? "Yes, send the next" : "Yes, sent",
                        Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        sent(to);
                        if (to >= parts.size()) say("All " + parts.size() + " parts were sent in order");
                        else share();
                    }
                }))
                .setNegativeButton("Not sent", Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        prefs.edit().remove("to:" + key()).apply();
                        updateSendButton();
                        say("Nothing was marked as sent");
                    }
                }));
        if (to < parts.size()) {
            b.setNeutralButton("Yes, but stop for now", Tap.w(new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int w) {
                    sent(to);
                    say("Press Send to continue with Part " + (to + 1));
                }
            }));
        }
        question = b.show();
    }

    private void sent(int to) {
        prefs.edit().putInt("next:" + key(), to).remove("to:" + key()).apply();
        updateSendButton();
    }

    // ------------------------------------------------------------------ leaving

    private void askCancel() {
        new AlertDialog.Builder(this).setTitle("Stop splitting?")
                .setPositiveButton("Stop", Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        if (!working) return;
                        cancel.set(true);
                        if (question != null) question.dismiss();
                        say("Stopping");
                    }
                }))
                .setNegativeButton("Continue", null)
                .show();
    }

    @Override
    public void onBackPressed() {
        if (working) askCancel();
        else if (setup.getVisibility() == View.VISIBLE && !parts.isEmpty()) showList();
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
