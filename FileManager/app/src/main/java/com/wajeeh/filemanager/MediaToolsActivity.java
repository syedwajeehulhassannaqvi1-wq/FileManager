package com.wajeeh.filemanager;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.media.*;
import android.net.Uri;
import android.os.*;
import android.provider.OpenableColumns;
import android.view.View;
import android.widget.*;
import com.wajeeh.fmedit.AacDelay;
import com.wajeeh.fmedit.JoinScan;
import com.wajeeh.fmedit.MediaTranscoder;
import com.wajeeh.fmedit.SoundDelay;
import java.io.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

public class MediaToolsActivity extends Activity {
    private static final String[] TOOLS = {"Change speed", "Volume", "Mute video", "Extract the sound", "Reduce file size",
            "Fade in and fade out", "Join videos"};
    private static final int FADE = 5, JOIN = 6, REQ_JOIN = 3;
    private static final long MIN_PART_MS = 100;
    private static final String[] STEP_NAMES = {"0.01 second", "0.1 second", "1 second", "1 minute"};
    private static final int[] STEP_MS = {10, 100, 1000, 60000};
    private static final int[] FADE_SECONDS = {0, 1, 2, 3, 5, 10};
    private LinearLayout root, panel;
    private TextView info, status;
    private VideoView view;
    private SeekBar bar;
    private CheckBox pitch;
    private Spinner format, res, abr, vbr, level, rate, fps, fadeIn, fadeOut;
    private long rangeStart = -1, rangeEnd = -1;
    private TextView rangeText, timeText;
    private SeekBar position;
    private boolean showingOriginal;
    private int resumeAt = -1;
    private int sought = -1;
    private int seekWhenReady = -1;
    private MediaPlayer media;
    private Spinner step;
    private boolean resumePlaying;
    private final List<Uri> joinList = new ArrayList<Uri>();
    private LinearLayout joinBox;
    private File savedFile;
    private final Runnable clock = new Runnable() {
        @Override public void run() {
            showTime();
            view.postDelayed(this, 500);
        }
    };
    private SeekBar quality;
    private String madeKey;
    private int mode;
    private EditText name, target;
    private Uri uri;
    private File result;
    private Uri savedUri;
    private String srcName = "file";
    private long size, durMs;
    private boolean isVideo, busy;
    private int tool, shortSide, lastVolume = 100;
    private final AtomicBoolean cancel = new AtomicBoolean();

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        ScrollView s = new ScrollView(this);
        s.addView(root);
        setContentView(s);
        button(root, "Select file", new Runnable() { public void run() {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
            i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"audio/*", "video/*"});
            startActivityForResult(i, 1);
        }});
        info = text("No file selected");
        view = new VideoView(this);
        view.setContentDescription("Player");
        root.addView(view, new LinearLayout.LayoutParams(-1, 400));
        view.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
            public void onPrepared(MediaPlayer m) {
                media = m;
                if (seekWhenReady < 0) return;
                final int to = seekWhenReady;
                seekWhenReady = -1;
                view.post(new Runnable() { public void run() { seek(to); }});
            }
        });
        timeText = text("");
        position = new SeekBar(this);
        position.setContentDescription("Playback position");
        position.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean user) { if (user) { seek(p); showTime(); } }
            public void onStartTrackingTouch(SeekBar s) { }
            public void onStopTrackingTouch(SeekBar s) { }
        });
        root.addView(position);
        LinearLayout play = row(root);
        button(play, "Back 10 s", new Runnable() { public void run() { jump(-10000); }});
        button(play, "Play", new Runnable() { public void run() { sought = -1; view.start(); }});
        button(play, "Forward 10 s", new Runnable() { public void run() { jump(10000); }});
        LinearLayout halt = row(root);
        button(halt, "Pause", new Runnable() { public void run() { view.pause(); }});
        button(halt, "Stop", new Runnable() { public void run() { view.pause(); seek(0); showTime(); }});
        TextView stepTitle = text("Step size, to find the exact moment");
        step = new Spinner(this);
        step.setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item, STEP_NAMES));
        step.setPrompt("Step size");
        step.setId(View.generateViewId());
        stepTitle.setLabelFor(step.getId());
        step.setSelection(1);
        root.addView(step);
        LinearLayout steps = row(root);
        button(steps, "Step back", new Runnable() { public void run() { view.pause(); jump(-STEP_MS[step.getSelectedItemPosition()]); }});
        button(steps, "Step forward", new Runnable() { public void run() { view.pause(); jump(STEP_MS[step.getSelectedItemPosition()]); }});
        final int only = getIntent().getIntExtra("tool", -1);
        for (int i = 0; only < 0 && i < TOOLS.length; i++) {
            final int t = i;
            button(root, TOOLS[i], new Runnable() { public void run() { show(t); }});
        }
        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        root.addView(panel);
        status = text("");
        if (getIntent().getData() != null) load(getIntent().getData());
        show(Math.max(0, only));
    }

    private TextView text(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(17);
        root.addView(t);
        return t;
    }

    private Button button(LinearLayout to, String label, final Runnable r) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            if (busy && !label(v).equals("Cancel processing")) say("Please wait, or press Cancel processing");
            else { DetailLog.add(DetailLog.EDIT, "Media tools: " + "button " + label(v)); r.run(); }
        }});
        if (to.getOrientation() == LinearLayout.HORIZONTAL) {
            b.setMinWidth(0);
            b.setMinimumWidth(0);
            to.addView(b, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));
        } else to.addView(b);
        return b;
    }

    private LinearLayout row(LinearLayout parent) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        parent.addView(r);
        return r;
    }

    private static String time(long ms) {
        return String.format(Locale.US, "%d:%02d.%03d", ms / 60000, ms / 1000 % 60, ms % 1000);
    }

    private void showTime() {
        if (uri == null) return;
        int at = now();
        int length = showingOriginal ? (int) durMs : Math.max(0, view.getDuration());
        if (position.getMax() != length) position.setMax(length);
        if (view.isPlaying() && Math.abs(position.getProgress() - at) < 1000) return;
        position.setProgress(at);
        String s = (showingOriginal ? "Original file. " : "Result. ") + "Position " + time(at) + " of " + time(length);
        if (s.contentEquals(timeText.getText())) return;
        timeText.setText(s);
        if (Build.VERSION.SDK_INT >= 30) position.setStateDescription(time(at) + " of " + time(length));
        else position.setContentDescription("Playback position, " + time(at));
    }

    private void jump(int by) {
        int length = showingOriginal ? (int) durMs : view.getDuration();
        int to = Math.max(0, Math.min(length, now() + by));
        seek(to);
        showTime();
        say("Position " + time(to));
    }

    private int now() {
        return sought >= 0 && !view.isPlaying() ? sought : view.getCurrentPosition();
    }

    private void seek(int ms) {
        sought = view.isPlaying() ? -1 : ms;
        if (Build.VERSION.SDK_INT >= 26 && media != null) {
            try {
                media.seekTo((long) ms, MediaPlayer.SEEK_CLOSEST);
                return;
            } catch (IllegalStateException e) {
                media = null;
            }
        }
        view.seekTo(ms);
    }

    private void forgetPlace() {
        media = null;
        sought = -1;
        resumeAt = -1;
        seekWhenReady = -1;
    }

    private void showOriginal() {
        if (uri == null) return;
        forgetPlace();
        view.setVideoURI(uri);
        showingOriginal = true;
    }

    private void mark(boolean start) {
        if (uri == null) { say("Select a file first"); return; }
        if (!showingOriginal) {
            showOriginal();
            say("The original file is loaded again. Go to the wanted moment, then set the marker");
            return;
        }
        long at = now();
        if (start) {
            if (at >= (rangeEnd >= 0 ? rangeEnd : durMs)) { say("The start must be before the end"); return; }
            rangeStart = at;
        } else {
            if (at <= Math.max(0, rangeStart)) { say("The end must be after the start"); return; }
            rangeEnd = Math.min(at, durMs);
        }
        result = null;
        showRange();
        say((start ? "Start set at " : "End set at ") + time(at));
    }

    private void showRange() {
        String s = rangeStart < 0 && rangeEnd < 0 ? "The whole file is used."
                : "Used part: from " + time(Math.max(0, rangeStart)) + " to " + time(rangeEnd >= 0 ? rangeEnd : durMs) + ".";
        if ((rangeStart > 0 || rangeEnd >= 0) && isVideo && (tool == 1 || tool == FADE)) {
            s += " To cut exactly here the picture is made again, which takes longer.";
        }
        rangeText.setText(s);
    }

    private long rangeStartUs() { return rangeStart > 0 ? rangeStart * 1000L : 0; }

    private long rangeEndUs() { return rangeEnd >= 0 ? rangeEnd * 1000L : -1; }

    private long usedMs() {
        return Math.max(1, (rangeEnd >= 0 ? rangeEnd : durMs) - Math.max(0, rangeStart));
    }

    private String nameOf(Uri u) {
        if ("file".equals(u.getScheme())) return new File(u.getPath()).getName();
        if (u.equals(uri)) return srcName;
        return String.valueOf(u.getLastPathSegment());
    }

    private void showJoinList() {
        joinBox.removeAllViews();
        for (int i = 0; i < joinList.size(); i++) {
            final int at = i;
            String n = nameOf(joinList.get(i));
            TextView t = new TextView(this);
            t.setText((i + 1) + ". " + n);
            t.setTextSize(17);
            joinBox.addView(t);
            LinearLayout r = row(joinBox);
            button(r, "Move up", new Runnable() { public void run() { moveJoin(at, -1); }}).setContentDescription("Move up, number " + (i + 1) + ", " + n);
            button(r, "Move down", new Runnable() { public void run() { moveJoin(at, 1); }}).setContentDescription("Move down, number " + (i + 1) + ", " + n);
            button(r, "Remove", new Runnable() { public void run() {
                String gone = nameOf(joinList.remove(at));
                result = null;
                showJoinList();
                focusJoin(Math.min(at, joinList.size() - 1), 2);
                say("Removed " + gone);
            }}).setContentDescription("Remove number " + (i + 1) + ", " + n);
        }
    }

    private void moveJoin(int at, int by) {
        int to = at + by;
        if (to < 0 || to >= joinList.size()) { say("It cannot move further"); return; }
        Collections.swap(joinList, at, to);
        result = null;
        showJoinList();
        focusJoin(to, by < 0 ? 0 : 1);
        say(nameOf(joinList.get(to)) + " is now number " + (to + 1));
    }

    private void focusJoin(int item, int which) {
        if (item < 0) return;
        final View b = ((LinearLayout) joinBox.getChildAt(item * 2 + 1)).getChildAt(which);
        b.postDelayed(new Runnable() { public void run() {
            b.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED);
        }}, 200);
    }

    private static String label(View v) { return ((Button) v).getText().toString(); }

    private Spinner combo(String title, String... items) {
        TextView t = new TextView(this);
        t.setText(title);
        panel.addView(t);
        Spinner s = new Spinner(this);
        s.setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item, items));
        s.setTag(title);
        s.setPrompt(title);
        s.setId(View.generateViewId());
        t.setLabelFor(s.getId());
        panel.addView(s);
        return s;
    }

    private void onPick(Spinner s, final Runnable r) {
        s.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> a, View v, int p, long id) {
                if (p > 0) { r.run(); a.setSelection(0); }
            }
            public void onNothingSelected(AdapterView<?> a) { }
        });
    }

    private void slider(final boolean speed) {
        final TextView t = new TextView(this);
        panel.addView(t);
        bar = new SeekBar(this);
        bar.setMax(speed ? 400 : 200);
        if (Build.VERSION.SDK_INT >= 26) bar.setMin(speed ? 25 : 0);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean user) {
                String v = speed ? "Speed " + Math.max(25, p) / 100f + "x" : "Volume " + p + " percent";
                t.setText(v);
                s.setContentDescription(speed ? "Speed" : "Volume");
                if (Build.VERSION.SDK_INT >= 30) s.setStateDescription(v);
                else s.setContentDescription(v);
                result = null;
            }
            public void onStartTrackingTouch(SeekBar s) { }
            public void onStopTrackingTouch(SeekBar s) { }
        });
        panel.addView(bar);
        bar.setProgress(1);
        bar.setProgress(100);
    }

    private void set(final int value, String title) {
        button(panel, title, new Runnable() { public void run() { bar.setProgress(value); sayValue(); }});
    }

    private void step(final int by, String title) {
        button(panel, title, new Runnable() { public void run() { bar.setProgress(bar.getProgress() + by); sayValue(); }});
    }

    private void sayValue() {
        say(tool == 0 ? "Speed " + Math.max(25, bar.getProgress()) / 100f + "x" : "Volume " + bar.getProgress() + " percent");
    }

    private void show(int t) {
        tool = t;
        DetailLog.add(DetailLog.EDIT, "Media tools: " + "opened " + TOOLS[t]);
        String title = t == JOIN && uri != null && !isVideo ? "Join audio files" : TOOLS[t];
        setTitle(title);
        result = null;
        rangeStart = -1;
        rangeEnd = -1;
        panel.removeAllViews();
        if (t != JOIN) {
            rangeText = new TextView(this);
            rangeText.setTextSize(17);
            panel.addView(rangeText);
            LinearLayout marks = row(panel);
            button(marks, "Set Start here", new Runnable() { public void run() { mark(true); }});
            button(marks, "Set End here", new Runnable() { public void run() { mark(false); }});
            button(marks, "Use whole file", new Runnable() { public void run() {
                rangeStart = -1;
                rangeEnd = -1;
                result = null;
                showRange();
                say("The whole file is used");
            }});
            showRange();
        }
        if (t == 0) {
            slider(true);
            final int[] v = {25, 50, 75, 100, 125, 150, 175, 200, 250, 300, 400};
            final Spinner s = combo("Speed options", "Choose", "0.25x", "0.5x", "0.75x", "1.0x", "1.25x", "1.5x", "1.75x", "2.0x", "2.5x", "3.0x", "4.0x");
            onPick(s, new Runnable() { public void run() { bar.setProgress(v[s.getSelectedItemPosition() - 1]); sayValue(); }});
            step(-5, "Decrease speed");
            step(5, "Increase speed");
            set(100, "Reset to original speed");
            pitch = new CheckBox(this);
            pitch.setText("Preserve original pitch");
            pitch.setChecked(true);
            panel.addView(pitch);
        } else if (t == 1) {
            slider(false);
            final int[] v = {0, 10, 20, 30, 40, 50, 60, 70, 80, 90, 100, 125, 150, 200};
            String[] items = new String[v.length + 1];
            items[0] = "Choose";
            for (int i = 0; i < v.length; i++) items[i + 1] = v[i] + "%";
            final Spinner s = combo("Volume options", items);
            onPick(s, new Runnable() { public void run() { bar.setProgress(v[s.getSelectedItemPosition() - 1]); sayValue(); }});
            step(-10, "Decrease volume");
            step(10, "Increase volume");
            button(panel, "Mute", new Runnable() { public void run() {
                if (bar.getProgress() > 0) lastVolume = bar.getProgress();
                bar.setProgress(0);
                sayValue();
            }});
            button(panel, "Unmute", new Runnable() { public void run() { bar.setProgress(lastVolume); sayValue(); }});
            set(100, "Reset volume");
        } else if (t == 3) {
            List<String> f = new ArrayList<String>(Arrays.asList("M4A", "AAC", "WAV", "FLAC"));
            if (AudioShrinker.opusSupported()) { f.add("OPUS"); f.add("OGG"); }
            format = combo("Audio format (WAV and FLAC ignore bitrate)", f.toArray(new String[0]));
            abr = combo("Audio quality and bitrate", "High 192", "Low 96", "Medium 128", "Very high 320", "Original quality, copy", "64", "160", "256");
            rate = combo("Sample rate (OPUS and OGG are always 48000)", "Original", "22050", "32000", "44100", "48000");
        } else if (t == FADE) {
            String[] items = new String[FADE_SECONDS.length];
            for (int i = 0; i < items.length; i++) items[i] = FADE_SECONDS[i] == 0 ? "No fade"
                    : FADE_SECONDS[i] + (FADE_SECONDS[i] == 1 ? " second" : " seconds");
            fadeIn = combo("Fade in at the start", items);
            fadeOut = combo("Fade out at the end", items);
            fadeIn.setSelection(2);
            fadeOut.setSelection(2);
        } else if (t == JOIN) {
            TextView help = new TextView(this);
            help.setText("The files are joined in this order. Whole files are joined. A video of another shape gets black borders.");
            panel.addView(help);
            joinList.clear();
            if (uri != null) joinList.add(uri);
            joinBox = new LinearLayout(this);
            joinBox.setOrientation(LinearLayout.VERTICAL);
            panel.addView(joinBox);
            showJoinList();
            button(panel, "Add files to join", new Runnable() { public void run() {
                if (uri == null) { say("Select a file first"); return; }
                view.pause();
                startActivityForResult(new Intent(MediaToolsActivity.this, StudioListActivity.class)
                        .putExtra("type", isVideo ? "video" : "audio")
                        .putExtra(StudioListActivity.EXTRA_PICK, true), REQ_JOIN);
            }});
        } else if (t == 4) {
            level = combo("Compression level", "Medium compression", "Low compression", "High compression", "Maximum compression");
            List<String> r = new ArrayList<String>();
            r.add("Original resolution");
            for (int p : new int[]{2160, 1440, 1080, 720, 480, 360, 240}) if (p <= shortSide) r.add(p + "p");
            res = combo("Video resolution", r.toArray(new String[0]));
            vbr = combo("Video bitrate (kbps)", "Automatic", "4000", "2000", "1000", "600", "300");
            abr = combo("Audio bitrate (kbps)", "128", "64", "96", "192", "256", "320", "Original audio");
            rate = combo("Sample rate", "Original", "22050", "32000", "44100", "48000");
            fps = combo("Frame rate", "Original", "60", "50", "30", "25", "24", "15");
            if (!isVideo && AudioShrinker.opusSupported()) format = combo("Output format", "M4A", "OGG, WhatsApp voice");
            else format = combo("Output format", isVideo ? "MP4" : "M4A");
            final TextView ql = new TextView(this);
            ql.setText("Quality 100 percent");
            panel.addView(ql);
            quality = new SeekBar(this);
            quality.setMax(100);
            quality.setProgress(100);
            quality.setContentDescription("Quality 100 percent");
            quality.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                public void onProgressChanged(SeekBar s, int p, boolean user) {
                    String v = "Quality " + Math.max(10, p) + " percent";
                    ql.setText(v);
                    s.setContentDescription(v);
                    if (Build.VERSION.SDK_INT >= 30) s.setStateDescription(v);
                }
                public void onStartTrackingTouch(SeekBar s) { }
                public void onStopTrackingTouch(SeekBar s) { }
            });
            panel.addView(quality);
            final Spinner q = combo("Target size", "No target", "1 MB", "5 MB", "10 MB", "20 MB", "50 MB", "100 MB");
            target = new EditText(this);
            target.setHint("Custom target in MB (1 GB is 1024)");
            target.setInputType(8194);
            panel.addView(target);
            q.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                int before = 0;
                public void onItemSelected(AdapterView<?> a, View v, int p, long id) {
                    if (p > 0) target.setText(q.getSelectedItem().toString().split(" ")[0]);
                    else if (before > 0) target.setText("");
                    before = p;
                }
                public void onNothingSelected(AdapterView<?> a) { }
            });
            if (!isVideo) {
                for (Spinner s : new Spinner[]{res, vbr, fps}) {
                    s.setVisibility(View.GONE);
                    panel.getChildAt(panel.indexOfChild(s) - 1).setVisibility(View.GONE);
                }
            }
            button(panel, "Estimate size", new Runnable() { public void run() {
                if (uri == null) say("Select a file first");
                else if (isVideo && videoRate() < 100000) say("That target size is too small for this file");
                else say("Estimated size " + Util.humanSize((videoRate() + audioRate()) / 8 * usedMs() / 1000));
            }});
        }
        name = new EditText(this);
        name.setHint("New file name (optional)");
        panel.addView(name);
        button(panel, "Preview", new Runnable() { public void run() { make(0); }});
        button(panel, "Save", new Runnable() { public void run() { make(1); }});
        button(panel, "Save to Memory Card or another folder", new Runnable() { public void run() { make(2); }});
        button(panel, "Cancel processing", new Runnable() { public void run() {
            if (!busy) { say("Nothing is being processed"); return; }
            cancel.set(true);
            say("Cancelling");
        }});
        button(panel, "Cancel changes", new Runnable() { public void run() { show(tool); showOriginal(); say("Changes cancelled"); }});
        button(panel, "Open or play saved file", new Runnable() { public void run() {
            if (savedUri == null) { say("Nothing saved yet"); return; }
            forgetPlace();
            view.setVideoURI(savedUri);
            showingOriginal = false;
            view.start();
        }});
        button(panel, "Share saved file", new Runnable() { public void run() {
            if (savedFile != null && savedFile.exists()) Util.share(MediaToolsActivity.this, savedFile);
            else if (savedUri != null) {
                Intent i = new Intent(Intent.ACTION_SEND).setType(isVideo && tool != 3 ? "video/*" : "audio/*")
                        .putExtra(Intent.EXTRA_STREAM, savedUri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                startActivity(Intent.createChooser(i, "Share"));
            } else say("Nothing saved yet");
        }});
    }

    @Override public void onBackPressed() {
        if (busy) say("Work is running. Press Cancel processing first");
        else super.onBackPressed();
    }

    @Override protected void onResume() {
        super.onResume();
        if (resumeAt >= 0) {
            seekWhenReady = resumeAt;
            seek(resumeAt);
            if (resumePlaying) { sought = -1; view.start(); }
            resumeAt = -1;
        }
        view.post(clock);
    }

    @Override protected void onPause() {
        super.onPause();
        resumeAt = now();
        resumePlaying = view.isPlaying();
        view.pause();
        view.removeCallbacks(clock);
    }

    @Override protected void onDestroy() {
        cancel.set(true);
        File[] temp = getCacheDir().listFiles();
        if (temp != null)
            for (File f : temp)
                if (f.getName().startsWith("preview.") || f.getName().equals("sound.m4a") || f.getName().equals("picture.mp4")) f.delete();
        super.onDestroy();
    }

    @Override protected void onActivityResult(int req, int res, Intent d) {
        if (res != RESULT_OK || d == null) return;
        if (req == 1) { load(d.getData()); show(tool); }
        else if (req == REQ_JOIN) {
            ArrayList<String> paths = d.getStringArrayListExtra(StudioListActivity.EXTRA_PATHS);
            if (paths == null) return;
            for (String p : paths) joinList.add(Uri.fromFile(new File(p)));
            this.result = null;
            showJoinList();
            say(joinList.size() + " files in the list");
        } else if (result != null) keep(d.getData());
    }

    private void load(Uri u) {
        MediaMetadataRetriever m = new MediaMetadataRetriever();
        try {
            m.setDataSource(this, u);
            durMs = Long.parseLong(m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
            if (durMs <= 0) throw new IOException("no duration");
            String w = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
            String h = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
            isVideo = w != null && h != null;
            shortSide = isVideo ? Math.min(Integer.parseInt(w), Integer.parseInt(h)) : 0;
            uri = u;
            size = 0;
            if ("file".equals(u.getScheme())) {
                File f = new File(u.getPath());
                srcName = f.getName();
                size = f.length();
            } else {
                android.database.Cursor c = getContentResolver().query(u, null, null, null, null);
                if (c != null && c.moveToFirst()) {
                    srcName = c.getString(c.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME));
                    size = c.getLong(c.getColumnIndexOrThrow(OpenableColumns.SIZE));
                }
                if (c != null) c.close();
            }
            if (srcName == null) srcName = "file";
            String kindOfFile = srcName.contains(".") ? srcName.substring(srcName.lastIndexOf('.') + 1).toUpperCase(Locale.US)
                    : String.valueOf(getContentResolver().getType(u));
            info.setText(srcName + ", " + kindOfFile + ", " + Util.humanSize(size) + ", " + durMs / 60000 + " minutes " + durMs / 1000 % 60 + " seconds");
            showOriginal();
            DetailLog.add(DetailLog.EDIT, "Media tools: " + "file " + info.getText());
        } catch (Exception e) {
            uri = null;
            info.setText("This file is damaged or not supported");
            DetailLog.add(DetailLog.EDIT, "Media tools: " + "cannot open " + u + " " + e);
            say("This file is damaged or not supported");
        } finally {
            try { m.release(); } catch (Exception ignored) { }
        }
    }

    private void say(String s) { DetailLog.add(DetailLog.EDIT, "Media tools: " + s); status.setText(s); status.announceForAccessibility(s); }

    private static int number(Spinner s) {
        String t = s.getSelectedItem().toString().replaceAll("[^0-9]", "");
        return t.length() == 0 ? 0 : Integer.parseInt(t);
    }

    private double targetMb() {
        try { return Double.parseDouble(target.getText().toString().trim()); } catch (NumberFormatException e) { return 0; }
    }

    private int audioRate() {
        int chosen = number(abr) * 1000;
        if (tool != 4 || isVideo) return chosen;
        if (targetMb() > 0) return (int) Math.min(320000, targetMb() * 8388608 * 0.95 / (usedMs() / 1000.0));
        double[] f = {1, 1.25, 0.75, 0.5};
        double wanted = (chosen > 0 ? chosen : 128000)
                * f[level.getSelectedItemPosition()] * Math.max(10, quality.getProgress()) / 100;
        if (size > 0) wanted = Math.min(wanted, size * 8000.0 / Math.max(1, durMs) * 0.8);
        return (int) Math.max(32000, Math.min(320000, wanted));
    }

    private String settings() {
        StringBuilder k = new StringBuilder(tool + " " + uri);
        k.append("; range ").append(rangeStart).append('-').append(rangeEnd);
        if (tool == JOIN) k.append("; files ").append(joinList);
        for (int i = 0; i < panel.getChildCount(); i++) {
            View c = panel.getChildAt(i);
            if (c == name) continue;
            if (c instanceof Spinner) k.append("; ").append(((Spinner) c).getTag()).append(": ").append(((Spinner) c).getSelectedItem());
            else if (c instanceof SeekBar) k.append("; ").append(((SeekBar) c).getProgress());
            else if (c instanceof CheckBox) k.append("; preserve pitch: ").append(((CheckBox) c).isChecked());
            else if (c instanceof EditText) k.append("; target MB: ").append(((EditText) c).getText());
        }
        return k.toString();
    }

    private int videoRate() {
        if (!isVideo) return 0;
        String t = target.getText().toString().trim();
        try {
            if (t.length() > 0) return (int) (Double.parseDouble(t) * 8388608 * 0.95 / (usedMs() / 1000.0)) - (audioRate() > 0 ? audioRate() : 128000);
        } catch (NumberFormatException e) { return 0; }
        if (vbr.getSelectedItemPosition() > 0) return number(vbr) * 10 * quality.getProgress();
        double[] f = {0.55, 0.75, 0.35, 0.2};
        double old = size > 0 ? size * 8000.0 / Math.max(1, durMs) : 2000000;
        return (int) Math.max(100000, old * f[level.getSelectedItemPosition()] * Math.max(10, quality.getProgress()) / 100);
    }

    private void make(final int how) {
        mode = how;
        if (uri == null) { say("Select a file first"); return; }
        if ((tool == 2 || tool == 3) && !isVideo) { say("This tool needs a video"); return; }
        if (tool != JOIN && (rangeStart >= 0 || rangeEnd >= 0) && usedMs() < MIN_PART_MS) {
            say("The chosen part is shorter than a tenth of a second. Move the start or the end");
            return;
        }
        if (tool == JOIN && joinList.size() < 2) { say("Add at least one more file to join"); return; }
        if (tool == FADE && fadeIn.getSelectedItemPosition() == 0 && fadeOut.getSelectedItemPosition() == 0) {
            say("Choose a fade in or a fade out");
            return;
        }
        final String key = settings();
        if (how > 0 && result != null && result.exists() && key.equals(madeKey)) { deliver(); return; }
        final String kind = tool == 3 ? (String) format.getSelectedItem() : "";
        final boolean original = tool == 3 && !kind.equals("WAV") && !kind.equals("FLAC")
                && abr.getSelectedItem().toString().startsWith("Original");
        final boolean opus = kind.equals("OPUS") || kind.equals("OGG") || (tool == 4 && !isVideo && format.getSelectedItemPosition() == 1);
        String ext = opus ? (kind.equals("OPUS") ? ".opus" : ".ogg") : tool == 3 ? "." + kind.toLowerCase(Locale.US) : isVideo ? ".mp4" : ".m4a";
        if (original) {
            try { ext = AudioExport.copyExtension(this, uri); } catch (IOException e) { ext = null; }
            String needed = kind.equals("OPUS") || kind.equals("OGG") ? ".ogg" : ".m4a";
            if (!needed.equals(ext)) { say("This sound cannot be copied unchanged into this format. Choose another quality."); return; }
            if (kind.equals("AAC")) ext = ".aac";
            if (kind.equals("OPUS")) ext = ".opus";
        }
        final File out = new File(getCacheDir(), "preview" + ext);
        final int hz = tool == 3 || tool == 4 ? number(rate) : 0;
        final int frameRate = tool == 4 ? number(fps) : 0;
        final float value = tool < 2 ? (tool == 0 ? Math.max(25, bar.getProgress()) : bar.getProgress()) / 100f : 1f;
        final boolean keepPitch = tool != 0 || pitch.isChecked();
        final int a = tool == 3 || tool == 4 ? audioRate() : 0;
        final int v = tool == 4 ? videoRate() : 0;
        if (tool == 4 && (isVideo ? v < 100000 : a < 32000)) { say("That target size is too small for this file. Choose a larger size."); return; }
        final int side = tool == 4 && res.getSelectedItemPosition() > 0 ? Integer.parseInt(((String) res.getSelectedItem()).replace("p", "")) : 0;
        final long startUs = tool == JOIN ? 0 : rangeStartUs(), endUs = tool == JOIN ? -1 : rangeEndUs();
        final long inUs = tool == FADE ? FADE_SECONDS[fadeIn.getSelectedItemPosition()] * 1000000L : 0;
        final long outUs = tool == FADE ? FADE_SECONDS[fadeOut.getSelectedItemPosition()] * 1000000L : 0;
        final List<Uri> files = new ArrayList<Uri>(joinList);
        final boolean ranged = startUs > 0 || endUs >= 0;
        final long partUs = (endUs >= 0 ? endUs : durMs * 1000) - startUs;
        final boolean aacExact = original && kind.equals("AAC") && ranged;
        final boolean surround = aacExact && channelsOf(uri) > 2;
        view.stopPlayback();
        forgetPlace();
        silentPart = false;
        cancel.set(false);
        busy = true;
        DetailLog.add(DetailLog.EDIT, "Media tools: " + "settings " + key);
        final long began = SystemClock.elapsedRealtime();
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        say(surround ? "Processing started. To cut at your markers, the sound is encoded again at high quality."
                + " If this phone cannot keep surround sound, it becomes stereo"
                : aacExact ? "Processing started. To cut at your markers, the sound is encoded again at high quality"
                : "Processing started");
        new Thread() { public void run() {
            String error = null;
            try {
                out.delete();
                final int[] last = {-10};
                class P implements MediaTranscoder.Progress, AudioShrinker.Progress, VideoRemux.Progress {
                    int base = 0, span = 100;
                    VideoRemux.Progress listener() { return this; }
                    public void onProgress(int x) {
                        final int all = base + x * span / 100;
                        if (all >= last[0] + 10) { last[0] = all; runOnUiThread(new Runnable() { public void run() { say(all + " percent"); }}); }
                    }
                }
                P p = new P();
                Context c = MediaToolsActivity.this;
                if (tool == 1 || tool == FADE) {
                    AudioShrinker.Options o = new AudioShrinker.Options();
                    o.gain = tool == 1 ? value : 1f;
                    o.fadeInUs = inUs;
                    o.fadeOutUs = outUs;
                    o.startUs = startUs > 0 ? startUs : -1;
                    o.endUs = endUs;
                    o.totalUs = durMs * 1000;
                    if (!isVideo) {
                        AudioShrinker.process(c, uri, out, 48000, 192000, false, o, cancel, p);
                        exactLength(out, partUs, silence(o));
                    } else {
                        if (!hasSound(uri)) throw new IOException("This video has no sound");
                        File sound = new File(getCacheDir(), "sound.m4a");
                        boolean done = false;
                        if (startUs <= 0 && endUs < 0) {
                            try {
                                p.span = 80;
                                AudioShrinker.process(c, uri, sound, 48000, 192000, false, o, cancel, p);
                                p.base = 80;
                                p.span = 20;
                                VideoRemux.mux(c, uri, sound, out, 0, -1, cancel, p.listener());
                                done = true;
                            } catch (Exception e) {
                                if (cancel.get()) throw e;
                                DetailLog.add(DetailLog.EDIT, "Media tools: picture is saved again because " + e);
                                out.delete();
                            }
                        }
                        if (!done) {
                            MediaTranscoder.Job j = new MediaTranscoder.Job();
                            j.clips.add(new MediaTranscoder.Clip(uri, startUs, endUs));
                            j.audio = false;
                            j.exactSound = true;
                            File picture = new File(getCacheDir(), "picture.mp4");
                            p.base = 0;
                            p.span = 60;
                            transcode(j, picture, p);
                            o.startUs = startUs > 0 ? startUs : -1;
                            p.base = 60;
                            p.span = 30;
                            AudioShrinker.process(c, uri, sound, 48000, 192000, false, o, cancel, p);
                            p.base = 90;
                            p.span = 10;
                            VideoRemux.mux(c, Uri.fromFile(picture), sound, out, 0, -1, cancel, p.listener());
                            picture.delete();
                        }
                        if (!cancel.get()) exactLength(out, partUs, silence(o));
                    }
                } else if (original && !aacExact) {
                    boolean raw = kind.equals("AAC");
                    File copied = raw ? new File(getCacheDir(), "sound.m4a") : out;
                    AudioExport.copy(c, uri, copied, startUs, endUs, !raw, cancel);
                    if (raw) AudioExport.adts(c, Uri.fromFile(copied), out);
                } else if (kind.equals("WAV") || kind.equals("FLAC")) {
                    AudioExport.pcm(c, uri, out, hz, kind.equals("FLAC"), startUs, endUs, cancel, p);
                } else if (opus) {
                    AudioShrinker.Options o = new AudioShrinker.Options();
                    o.startUs = startUs > 0 ? startUs : -1;
                    o.endUs = endUs;
                    o.totalUs = durMs * 1000;
                    AudioShrinker.processOpus(c, uri, out, 48000, a > 0 ? a : 128000, o, cancel, p);
                } else if (tool == JOIN) {
                    MediaTranscoder.Job j = new MediaTranscoder.Job();
                    j.video = isVideo;
                    for (Uri u : files) j.clips.add(new MediaTranscoder.Clip(u, 0, -1));
                    j.cleanJoins = true;
                    if (isVideo) {
                        j.clips.clear();
                        j.exactSound = true;
                        for (int i = 0; i < files.size(); i++) {
                            long[] b = JoinScan.bounds(c, files.get(i), i, files.size());
                            j.clips.add(new MediaTranscoder.Clip(files.get(i), b[0], b[1]));
                        }
                    }
                    if (isVideo) joinVideos(j, files, out, p);
                    else transcode(j, out, p);
                    silentPart = j.soundLeftOut;
                    if (!cancel.get()) exactJoin(out, j);
                } else {
                    MediaTranscoder.Job j = new MediaTranscoder.Job();
                    j.clips.add(new MediaTranscoder.Clip(uri, startUs, endUs));
                    j.speed = value;
                    j.holdFirstPicture = tool == 0;
                    j.exactSound = startUs > 0 || endUs >= 0;
                    j.keepPitch = keepPitch;
                    j.video = tool != 3 && isVideo;
                    j.audio = tool != 2;
                    j.copyVideo = tool == 2;
                    j.audioBitrate = surround ? 384000 : aacExact ? 256000 : a;
                    j.keepChannels = surround;
                    j.audioRate = hz;
                    j.videoBitrate = v;
                    j.maxShortSide = side;
                    j.maxFps = frameRate;
                    boolean aac = kind.equals("AAC");
                    File first = aac ? new File(getCacheDir(), "sound.m4a") : out;
                    try {
                        transcode(j, first, p);
                    } catch (Exception e) {
                        if (!j.keepChannels || cancel.get()) throw e;
                        DetailLog.add(DetailLog.EDIT, "Media tools: surround sound cannot be made here, using stereo: " + e);
                        first.delete();
                        j.keepChannels = false;
                        j.audioBitrate = 256000;
                        transcode(j, first, p);
                    }
                    if (!aac && !cancel.get() && (j.audio || ranged)) {
                        exactLength(first, (long) (partUs / (double) value), j.audio ? AacDelay.of(j) : -1);
                    }
                    if (aac && !cancel.get()) aacFile(c, j, first, out, startUs, endUs, p);
                }
                if (cancel.get()) error = "Cancelled";
                else if (tool == 2 && hasSound(out)) error = "Failed: the sound is still there";
                else if (tool == 4 && size > 0 && out.length() >= size) error = "This file could not be made smaller with these settings";
            } catch (Exception e) {
                DetailLog.add(DetailLog.EDIT, "Media tools: " + "error " + android.util.Log.getStackTraceString(e));
                error = cancel.get() ? "Cancelled" : "Failed: " + e.getMessage();
            }
            final String end = error;
            runOnUiThread(new Runnable() { public void run() {
                busy = false;
                getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                new File(getCacheDir(), "sound.m4a").delete();
                new File(getCacheDir(), "picture.mp4").delete();
                if (end != null) { out.delete(); showOriginal(); say(end); return; }
                DetailLog.add(DetailLog.EDIT, "Media tools: " + "made " + out.length() + " bytes in " + (SystemClock.elapsedRealtime() - began) + " ms");
                result = out;
                madeKey = key;
                if (mode > 0) { showOriginal(); deliver(); }
                else { forgetPlace(); view.setVideoPath(out.getPath()); showingOriginal = false; view.start(); say(silentPart
                        ? "Preview is playing. The sound of one video cannot be read on this phone, so that part is silent"
                        : "Preview is playing"); }
            }});
        }}.start();
    }

    private volatile boolean silentPart;

    private void transcode(MediaTranscoder.Job j, File to, MediaTranscoder.Progress p) throws Exception {
        try {
            MediaTranscoder.run(this, j, to, cancel, p);
        } catch (RuntimeException e) {
            if (!isVideo || !j.video || cancel.get() || (j.maxShortSide != 0 && j.maxShortSide <= 720)) throw e;
            DetailLog.add(DetailLog.EDIT, "Media tools: trying a smaller picture after " + e);
            to.delete();
            j.maxShortSide = 720;
            MediaTranscoder.run(this, j, to, cancel, p);
        }
    }

    private void joinVideos(MediaTranscoder.Job j, List<Uri> files, File out, MediaTranscoder.Progress p)
            throws Exception {
        j.skipBadSound = true;
        List<MediaTranscoder.Clip> smooth = new ArrayList<MediaTranscoder.Clip>(j.clips);
        int[] sides = {0, 720, 0, 480};
        for (int i = 0; ; i++) {
            j.clips.clear();
            if (i < 2) j.clips.addAll(smooth);
            else for (Uri u : files) j.clips.add(new MediaTranscoder.Clip(u, 0, -1));
            j.exactSound = i < 2;
            j.cleanJoins = i < 2;
            j.maxShortSide = sides[i];
            try {
                transcode(j, out, p);
                return;
            } catch (Exception e) {
                if (i == sides.length - 1 || cancel.get()) throw e;
                DetailLog.add(DetailLog.EDIT, "Media tools: join, trying another way after " + e);
                out.delete();
            }
        }
    }

    private void aacFile(Context c, MediaTranscoder.Job j, File made, File out, long startUs, long endUs,
                         MediaTranscoder.Progress p) throws Exception {
        int silence = AacDelay.of(j), skip = 0, most = Integer.MAX_VALUE;
        if (silence >= 0) {
            int rate = SoundDelay.rate(j);
            int more = (1024 - silence % 1024) % 1024;
            long moreUs = rate > 0 ? Math.round(more * 1000000.0 / rate) : 0;
            if (more > 0 && moreUs > 0 && startUs >= moreUs) {
                j.clips.clear();
                j.clips.add(new MediaTranscoder.Clip(uri, startUs - moreUs, endUs));
                j.exactSound = true;
                made.delete();
                transcode(j, made, p);
                skip = (silence + more) / 1024;
            } else {
                skip = silence / 1024;
            }
            long frames = Math.round(j.madeSoundUs() * (double) rate / 1000000.0);
            if (frames > 0) most = (int) ((silence + frames + 1023) / 1024) - skip;
        }
        AudioExport.adts(c, Uri.fromFile(made), out, skip, most);
    }

    private int channelsOf(Uri u) {
        MediaExtractor x = new MediaExtractor();
        try {
            x.setDataSource(this, u, null);
            for (int i = 0; i < x.getTrackCount(); i++) {
                MediaFormat f = x.getTrackFormat(i);
                if (f.getString(MediaFormat.KEY_MIME).startsWith("audio/")) return f.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
            }
        } catch (Exception e) {
            DetailLog.add(DetailLog.EDIT, "Media tools: the number of channels is not known: " + e);
        } finally {
            x.release();
        }
        return 2;
    }

    private void exactJoin(File out, MediaTranscoder.Job j) {
        try {
            if (!j.video) {
                Mp4Length.setGapless(out, j.madeSoundUs(), AacDelay.of(j));
                return;
            }
            long planned = j.madeLengthUs(), made;
            MediaMetadataRetriever r = new MediaMetadataRetriever();
            try {
                r.setDataSource(out.getPath());
                made = Long.parseLong(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)) * 1000;
            } finally {
                r.release();
            }
            if (planned > 0 && Math.abs(made - planned) < 300000) Mp4Length.set(out, planned, AacDelay.of(j));
        } catch (Exception e) {
            DetailLog.add(DetailLog.EDIT, "Media tools: the join stays as it was made: " + e);
        }
    }

    private static int silence(AudioShrinker.Options o) {
        return SoundDelay.of(o.madeEncoder, o.madeRate, o.madeChannels, o.madeBitrate);
    }

    private static void exactLength(File f, long us, int silence) {
        try {
            Mp4Length.set(f, us, silence);
        } catch (Exception e) {
            DetailLog.add(DetailLog.EDIT, "Media tools: the exact length could not be written: " + e);
        }
    }

    private boolean hasSound(Uri u) throws IOException {
        MediaExtractor x = new MediaExtractor();
        try {
            x.setDataSource(this, u, null);
            for (int i = 0; i < x.getTrackCount(); i++)
                if (x.getTrackFormat(i).getString(MediaFormat.KEY_MIME).startsWith("audio/")) return true;
            return false;
        } finally { x.release(); }
    }

    private static boolean hasSound(File f) throws IOException {
        MediaExtractor x = new MediaExtractor();
        try {
            x.setDataSource(f.getPath());
            for (int i = 0; i < x.getTrackCount(); i++)
                if (x.getTrackFormat(i).getString(MediaFormat.KEY_MIME).startsWith("audio/")) return true;
            return false;
        } finally { x.release(); }
    }

    private String fileName() {
        String base = name.getText().toString().trim().replaceAll("[/\\\\:*?\"<>|]", "_");
        if (base.length() == 0) base = srcName.replaceAll("\\.[^.]*$", "") + (tool == JOIN ? " joined" : " edited");
        return base + result.getName().substring(result.getName().lastIndexOf('.'));
    }

    private void deliver() {
        if (mode == 2) {
            startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE, fileName()), 2);
        } else keep(null);
    }

    private void keep(final Uri chosen) {
        File dir = "file".equals(uri.getScheme()) ? new File(uri.getPath()).getParentFile() : null;
        if (dir == null || !dir.canWrite()) dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        if (tool == FADE || tool == JOIN) {
            File studio = new File(Util.internalRoot(), "Media Studio");
            if (studio.isDirectory() || studio.mkdirs()) dir = studio;
        }
        final File from = result, to = chosen == null ? Util.uniqueFile(dir, fileName()) : null;
        busy = true;
        say("Saving");
        new Thread() { public void run() {
            String msg;
            try (InputStream in = new FileInputStream(from); OutputStream os = chosen == null ? new FileOutputStream(to) : getContentResolver().openOutputStream(chosen)) {
                byte[] buf = new byte[65536];
                for (int n; (n = in.read(buf)) > 0; ) os.write(buf, 0, n);
                os.flush();
                String where = chosen == null ? to.getPath() : "the chosen folder, " + chosen.getLastPathSegment();
                long made = from.length();
                msg = "Saved: " + where + ". Original " + Util.humanSize(size) + ", new " + Util.humanSize(made)
                        + (made < size ? ", saved " + Util.humanSize(size - made) : "")
                        + (silentPart ? ". The sound of one video cannot be read on this phone, so that part is silent" : "");
                savedUri = chosen == null ? Uri.fromFile(to) : chosen;
                savedFile = to;
                if (chosen == null) Util.scanPath(MediaToolsActivity.this, to.getPath());
                Util.changeStamp = System.currentTimeMillis();
            } catch (Exception e) {
                DetailLog.add(DetailLog.EDIT, "Media tools: save error " + android.util.Log.getStackTraceString(e));
                if (to != null) to.delete();
                msg = "Could not save: " + e.getMessage();
            }
            final String m = msg;
            runOnUiThread(new Runnable() { public void run() { busy = false; say(m); }});
        }}.start();
    }
}
