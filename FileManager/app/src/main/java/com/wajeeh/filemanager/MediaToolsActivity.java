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
import com.wajeeh.fmedit.MediaTranscoder;
import java.io.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Speed, volume, mute, extract sound and reduce size, with preview before saving. */
public class MediaToolsActivity extends Activity {
    private static final String[] TOOLS = {"Change speed", "Volume", "Mute video", "Extract the sound", "Reduce file size"};
    private LinearLayout root, panel;
    private TextView info, status;
    private VideoView view;
    private SeekBar bar;
    private CheckBox pitch;
    private Spinner format, res, abr, vbr, level, rate, fps;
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
        button(root, "Play", new Runnable() { public void run() { view.start(); }});
        button(root, "Pause", new Runnable() { public void run() { view.pause(); }});
        button(root, "Stop", new Runnable() { public void run() { view.pause(); view.seekTo(0); }});
        final int only = getIntent().getIntExtra("tool", -1);
        for (int i = 0; only < 0 && i < TOOLS.length; i++) {
            final int t = i;
            button(root, TOOLS[i], new Runnable() { public void run() { show(t); }});
        }
        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        root.addView(panel);
        status = text("");
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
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

    private void button(LinearLayout to, String label, final Runnable r) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            if (busy && !label(v).equals("Cancel processing")) say("Please wait, or press Cancel processing");
            else { DetailLog.add(DetailLog.EDIT, "Media tools: " + "button " + label(v)); r.run(); }
        }});
        to.addView(b);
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
            public void onItemSelected(AdapterView<?> a, View v, int p, long id) { if (p > 0) r.run(); }
            public void onNothingSelected(AdapterView<?> a) { }
        });
    }

    /** Speed: the bar holds hundredths. Volume: percent. */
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
                s.setContentDescription(v);
                if (Build.VERSION.SDK_INT >= 30) s.setStateDescription(v);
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
        button(panel, title, new Runnable() { public void run() { bar.setProgress(value); }});
    }

    private void step(final int by, String title) {
        button(panel, title, new Runnable() { public void run() { bar.setProgress(bar.getProgress() + by); }});
    }

    private void show(int t) {
        tool = t;
        DetailLog.add(DetailLog.EDIT, "Media tools: " + "opened " + TOOLS[t]);
        setTitle(TOOLS[t]);
        result = null;
        panel.removeAllViews();
        if (t == 0) {
            slider(true);
            final int[] v = {25, 50, 75, 100, 125, 150, 175, 200, 250, 300, 400};
            final Spinner s = combo("Speed options", "Choose", "0.25x", "0.5x", "0.75x", "1.0x", "1.25x", "1.5x", "1.75x", "2.0x", "2.5x", "3.0x", "4.0x");
            onPick(s, new Runnable() { public void run() { bar.setProgress(v[s.getSelectedItemPosition() - 1]); }});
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
            onPick(s, new Runnable() { public void run() { bar.setProgress(v[s.getSelectedItemPosition() - 1]); }});
            step(-10, "Decrease volume");
            step(10, "Increase volume");
            button(panel, "Mute", new Runnable() { public void run() {
                if (bar.getProgress() > 0) lastVolume = bar.getProgress();
                bar.setProgress(0);
            }});
            button(panel, "Unmute", new Runnable() { public void run() { bar.setProgress(lastVolume); }});
            set(100, "Reset volume");
        } else if (t == 3) {
            List<String> f = new ArrayList<String>(Arrays.asList("M4A", "AAC", "WAV", "FLAC"));
            if (AudioShrinker.opusSupported()) { f.add("OPUS"); f.add("OGG"); }
            format = combo("Audio format (WAV and FLAC ignore bitrate)", f.toArray(new String[0]));
            abr = combo("Audio quality and bitrate", "High 192", "Low 96", "Medium 128", "Very high 320", "Original quality, copy", "64", "160", "256");
            rate = combo("Sample rate (OPUS and OGG are always 48000)", "Original", "22050", "32000", "44100", "48000");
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
            button(panel, "Estimate size", new Runnable() { public void run() {
                if (uri == null) say("Select a file first");
                else if (isVideo && videoRate() < 100000) say("That target size is too small for this file");
                else say("Estimated size " + Util.humanSize((videoRate() + audioRate()) / 8 * durMs / 1000));
            }});
        }
        name = new EditText(this);
        name.setHint("New file name (optional)");
        panel.addView(name);
        button(panel, "Preview", new Runnable() { public void run() { make(0); }});
        button(panel, "Save", new Runnable() { public void run() { make(1); }});
        button(panel, "Save to Memory Card or another folder", new Runnable() { public void run() { make(2); }});
        button(panel, "Cancel processing", new Runnable() { public void run() { cancel.set(true); }});
        button(panel, "Cancel changes", new Runnable() { public void run() { show(tool); if (uri != null) view.setVideoURI(uri); say("Changes cancelled"); }});
        button(panel, "Open or play saved file", new Runnable() { public void run() {
            if (savedUri == null) { say("Nothing saved yet"); return; }
            view.setVideoURI(savedUri);
            view.start();
        }});
    }

    @Override public void onBackPressed() {
        if (busy) say("Work is running. Press Cancel processing first");
        else super.onBackPressed();
    }

    @Override protected void onDestroy() {
        cancel.set(true);
        File[] temp = getCacheDir().listFiles();
        if (temp != null)
            for (File f : temp)
                if (f.getName().startsWith("preview.") || f.getName().equals("sound.m4a")) f.delete();
        super.onDestroy();
    }

    @Override protected void onActivityResult(int req, int res, Intent d) {
        if (res != RESULT_OK || d == null) return;
        if (req == 1) { load(d.getData()); show(tool); }
        else if (result != null) keep(d.getData());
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
            view.setVideoURI(u);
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

    /** 0 = automatic. In Reduce file size an audio file follows target, or level and quality. */
    private int audioRate() {
        int chosen = number(abr) * 1000;
        if (tool != 4 || isVideo) return chosen;
        if (targetMb() > 0) return (int) Math.min(320000, targetMb() * 8388608 * 0.95 / (durMs / 1000.0));
        double[] f = {1, 1.25, 0.75, 0.5};
        return (int) Math.max(32000, Math.min(320000, (chosen > 0 ? chosen : 128000)
                * f[level.getSelectedItemPosition()] * Math.max(10, quality.getProgress()) / 100));
    }

    private String settings() {
        StringBuilder k = new StringBuilder(tool + " " + uri);
        for (int i = 0; i < panel.getChildCount(); i++) {
            View c = panel.getChildAt(i);
            if (c == name) continue;
            if (c instanceof Spinner) k.append("; ").append(((Spinner) c).getTag()).append(": ").append(((Spinner) c).getSelectedItem());
            else if (c instanceof SeekBar) k.append("; ").append(((SeekBar) c).getContentDescription());
            else if (c instanceof CheckBox) k.append("; preserve pitch: ").append(((CheckBox) c).isChecked());
            else if (c instanceof EditText) k.append("; target MB: ").append(((EditText) c).getText());
        }
        return k.toString();
    }

    private int videoRate() {
        if (!isVideo) return 0;
        String t = target.getText().toString().trim();
        try {
            if (t.length() > 0) return (int) (Double.parseDouble(t) * 8388608 * 0.95 / (durMs / 1000.0)) - (audioRate() > 0 ? audioRate() : 128000);
        } catch (NumberFormatException e) { return 0; }
        if (vbr.getSelectedItemPosition() > 0) return number(vbr) * 10 * quality.getProgress();
        double[] f = {0.55, 0.75, 0.35, 0.2};
        return (int) (size * 8000 / Math.max(1, durMs) * f[level.getSelectedItemPosition()] * Math.max(10, quality.getProgress()) / 100);
    }

    private void make(final int how) {
        mode = how;
        if (uri == null) { say("Select a file first"); return; }
        if ((tool == 2 || tool == 3) && !isVideo) { say("This tool needs a video"); return; }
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
        final int hz = tool >= 3 ? number(rate) : 0;
        final int frameRate = tool == 4 ? number(fps) : 0;
        final float value = tool < 2 ? (tool == 0 ? Math.max(25, bar.getProgress()) : bar.getProgress()) / 100f : 1f;
        final boolean keepPitch = tool != 0 || pitch.isChecked();
        final int a = tool >= 3 ? audioRate() : 0;
        final int v = tool == 4 ? videoRate() : 0;
        if (tool == 4 && (isVideo ? v < 100000 : a < 32000)) { say("That target size is too small for this file. Choose a larger size."); return; }
        final int side = tool == 4 && res.getSelectedItemPosition() > 0 ? Integer.parseInt(((String) res.getSelectedItem()).replace("p", "")) : 0;
        view.stopPlayback();
        cancel.set(false);
        busy = true;
        DetailLog.add(DetailLog.EDIT, "Media tools: " + "settings " + key);
        final long began = SystemClock.elapsedRealtime();
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        say("Processing started");
        new Thread() { public void run() {
            String error = null;
            try {
                out.delete();
                final int[] last = {-10};
                class P implements MediaTranscoder.Progress, AudioShrinker.Progress, VideoRemux.Progress {
                    int base = 0, span = 100;
                    public void onProgress(int x) {
                        final int all = base + x * span / 100;
                        if (all >= last[0] + 10) { last[0] = all; runOnUiThread(new Runnable() { public void run() { say(all + " percent"); }}); }
                    }
                }
                P p = new P();
                Context c = MediaToolsActivity.this;
                if (tool == 1) {
                    AudioShrinker.Options o = new AudioShrinker.Options();
                    o.gain = value;
                    o.totalUs = durMs * 1000;
                    File sound = isVideo ? new File(getCacheDir(), "sound.m4a") : out;
                    if (isVideo) p.span = 80;
                    AudioShrinker.process(c, uri, sound, 48000, 192000, false, o, cancel, p);
                    if (isVideo) { p.base = 80; p.span = 20; VideoRemux.mux(c, uri, sound, out, 0, -1, cancel, p); }
                } else if (original) {
                    boolean raw = kind.equals("AAC");
                    File copied = raw ? new File(getCacheDir(), "sound.m4a") : out;
                    AudioExport.copy(c, uri, copied, cancel);
                    if (raw) AudioExport.adts(c, Uri.fromFile(copied), out);
                } else if (kind.equals("WAV") || kind.equals("FLAC")) {
                    AudioExport.pcm(c, uri, out, hz, kind.equals("FLAC"), cancel, p);
                } else if (opus) {
                    AudioShrinker.runOpus(c, uri, out, 48000, a > 0 ? a : 128000, cancel, p);
                } else {
                    MediaTranscoder.Job j = new MediaTranscoder.Job();
                    j.clips.add(new MediaTranscoder.Clip(uri, 0, durMs * 1000));
                    j.speed = value;
                    j.keepPitch = keepPitch;
                    j.video = tool != 3 && isVideo;
                    j.audio = tool != 2;
                    j.copyVideo = tool == 2;
                    j.audioBitrate = a;
                    j.audioRate = hz;
                    j.videoBitrate = v;
                    j.maxShortSide = side;
                    j.maxFps = frameRate;
                    boolean aac = kind.equals("AAC");
                    File first = aac ? new File(getCacheDir(), "sound.m4a") : out;
                    MediaTranscoder.run(c, j, first, cancel, p);
                    if (aac) AudioExport.adts(c, Uri.fromFile(first), out);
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
                if (end != null) { out.delete(); view.setVideoURI(uri); say(end); return; }
                DetailLog.add(DetailLog.EDIT, "Media tools: " + "made " + out.length() + " bytes in " + (SystemClock.elapsedRealtime() - began) + " ms");
                result = out;
                madeKey = key;
                if (mode > 0) deliver();
                else { view.setVideoPath(out.getPath()); view.start(); say("Preview is playing"); }
            }});
        }}.start();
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
        if (base.length() == 0) base = srcName.replaceAll("\\.[^.]*$", "") + " edited";
        return base + result.getName().substring(result.getName().lastIndexOf('.'));
    }

    private void deliver() {
        if (mode == 2) {
            startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE, fileName()), 2);
        } else keep(null);
    }

    /** Copies the result to the chosen place, or next to the original, or to Download. */
    private void keep(final Uri chosen) {
        File dir = "file".equals(uri.getScheme()) ? new File(uri.getPath()).getParentFile() : null;
        if (dir == null || !dir.canWrite()) dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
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
                        + (made < size ? ", saved " + Util.humanSize(size - made) : "");
                savedUri = chosen == null ? Uri.fromFile(to) : chosen;
                if (chosen == null) Util.scanPath(MediaToolsActivity.this, to.getPath());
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
