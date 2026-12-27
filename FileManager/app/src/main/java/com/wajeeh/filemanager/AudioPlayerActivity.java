package com.wajeeh.filemanager;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.wajeeh.fmengine.FmTrack;
import com.wajeeh.fmplayer.FmEqualizer;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Music screen. The music itself is played by AudioService, so it keeps playing when this screen is closed,
 * with a notification, lock screen and headset buttons.
 */
public class AudioPlayerActivity extends Activity {

    private static final float[] SPEEDS = {0.5f, 0.75f, 1f, 1.1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f, 3f};

    private Button playBtn, rewBtn, fwdBtn;
    private android.widget.SeekBar bar;
    private TextView titleTv, info;
    private Uri currentUri;
    private String lastTitle = "";
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            refresh();
            handler.postDelayed(this, 500);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setVolumeControlStream(android.media.AudioManager.STREAM_MUSIC);   // the volume keys change the music volume
        buildScreen();
        Uri uri = uriFrom(getIntent());
        if (uri != null && (savedInstanceState == null || AudioService.instance == null)) {
            startFrom(uri);   // not again after a rotation: the song would start over
        } else if (uri == null && AudioService.instance == null) {
            DetailLog.toast(DetailLog.AUDIO, this, "Nothing is playing", Toast.LENGTH_LONG).show();
            finish();
        }
        askNotificationPermission();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        Uri uri = uriFrom(intent);
        if (uri != null) startFrom(uri);
    }

    private Uri uriFrom(Intent in) {
        Uri uri = in.getData();
        if (uri == null) {
            try {
                uri = (Uri) in.getParcelableExtra(Intent.EXTRA_STREAM);
            } catch (Throwable ignored) {
            }
        }
        return uri;
    }

    private void askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 9001);
        }
    }

    // ------------------------------------------------------------------ screen

    private Button makeButton(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(18);
        b.setAllCaps(false);
        return b;
    }

    private void buildScreen() {
        int pad = (int) (12 * getResources().getDisplayMetrics().density);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        titleTv = new TextView(this);
        titleTv.setTextSize(22);
        titleTv.setPadding(pad, pad, pad, pad);
        titleTv.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        root.addView(titleTv, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        PlayerControls controls = new PlayerControls(this, "track");
        playBtn = controls.play;
        Button prev = controls.prev;
        Button next = controls.next;
        Button rew = rewBtn = controls.rew;
        Button fwd = fwdBtn = controls.fwd;
        PlayerControls.setStep(rew, fwd, AudioService.instance != null
                ? AudioService.instance.step() / 1000 : PlayerPrefs.seekStepSec(this));
        root.addView(controls.row, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        bar = new android.widget.SeekBar(this);
        bar.setContentDescription("Seek bar, position");
        bar.setPadding(pad * 2, pad, pad * 2, pad);
        bar.setOnSeekBarChangeListener(Tap.w(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(android.widget.SeekBar b, int value, boolean fromUser) {
                AudioService s = AudioService.instance;
                if (fromUser && s != null) {
                    s.seekTo(value * 1000L);
                    b.setContentDescription("Seek bar, position " + fmtTime(value * 1000L));
                }
            }
            @Override public void onStartTrackingTouch(android.widget.SeekBar b) { }
            @Override public void onStopTrackingTouch(android.widget.SeekBar b) { }
        }));
        // screen reader swipes on the position bar step from where the music really is now
        bar.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public boolean performAccessibilityAction(View host, int action, Bundle args) {
                AudioService s = AudioService.instance;
                boolean fwd = action == android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD;
                boolean back = action == android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD;
                if (s == null || !(fwd || back)) return super.performAccessibilityAction(host, action, args);
                long t = Math.max(0, s.time() + (fwd ? s.step() : -s.step()));
                if (s.length() > 0) t = Math.min(t, s.length());
                s.seekTo(t);
                bar.setProgress((int) (t / 1000));
                bar.setContentDescription("Seek bar, position " + fmtTime(t));
                host.announceForAccessibility(fmtTime(t));
                return true;
            }
        });
        root.addView(bar, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        Button more = makeButton("More");
        root.addView(more, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        info = new TextView(this);
        info.setTextSize(16);
        info.setPadding(pad, pad, pad, pad);
        root.addView(info, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.addView(root);
        setContentView(scroll);

        playBtn.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) {
                AudioService s = AudioService.instance;
                if (s != null) s.toggle();
                else if (currentUri != null) startFrom(currentUri);   // after Stop
            }
        }));
        prev.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) {
                AudioService s = AudioService.instance;
                if (s != null) s.prev();
            }
        }));
        next.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) {
                AudioService s = AudioService.instance;
                if (s != null && !s.next()) say("This is the last track");
            }
        }));
        rew.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) {
                AudioService s = AudioService.instance;
                if (s != null) s.seekBy(-s.step());
            }
        }));
        fwd.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) {
                AudioService s = AudioService.instance;
                if (s != null) s.seekBy(s.step());
            }
        }));
        more.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) { showMore(); }
        }));
    }

    // ------------------------------------------------------------------ two-finger double tap = play / pause

    private boolean twoFingers, badTap;
    private long downTime, lastTwoTap;
    private float downX, downY;

    @Override
    public boolean dispatchTouchEvent(android.view.MotionEvent e) {
        int action = e.getActionMasked();
        int slop = android.view.ViewConfiguration.get(this).getScaledTouchSlop() * 3;
        if (action == android.view.MotionEvent.ACTION_DOWN) {
            twoFingers = false;
            badTap = false;
            downTime = e.getEventTime();
            downX = e.getX();
            downY = e.getY();
        } else if (action == android.view.MotionEvent.ACTION_POINTER_DOWN) {
            if (e.getPointerCount() > 2) badTap = true;
            if (!twoFingers) {
                twoFingers = true;
                android.view.MotionEvent cancel = android.view.MotionEvent.obtain(e);
                cancel.setAction(android.view.MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(cancel);   // so no button under a finger gets clicked
                cancel.recycle();
            }
        } else if (action == android.view.MotionEvent.ACTION_MOVE) {
            if (Math.abs(e.getX() - downX) > slop || Math.abs(e.getY() - downY) > slop) badTap = true;
        }
        if (!twoFingers) return super.dispatchTouchEvent(e);
        if (action == android.view.MotionEvent.ACTION_UP) {
            long now = e.getEventTime();
            if (badTap || now - downTime > 400) {
                lastTwoTap = 0;
            } else if (lastTwoTap > 0 && downTime - lastTwoTap < 450) {
                lastTwoTap = 0;
                playPause();
            } else {
                lastTwoTap = now;
            }
        }
        return true;
    }

    private void playPause() {
        AudioService s = AudioService.instance;
        if (s != null) s.toggle();
        else if (currentUri != null) startFrom(currentUri);   // after Stop
    }

    private void say(String text) {
        try {
            info.announceForAccessibility(text);
        } catch (Throwable ignored) {
        }
        DetailLog.toast(DetailLog.AUDIO, this, text, Toast.LENGTH_SHORT).show();
    }

    private static String fmtTime(long ms) {
        long s = Math.max(0, ms) / 1000;
        long h = s / 3600, m = (s % 3600) / 60, sec = s % 60;
        return h > 0 ? String.format(Locale.US, "%d:%02d:%02d", h, m, sec)
                : String.format(Locale.US, "%d:%02d", m, sec);
    }

    private static String fmtSpeed(float s) {
        return s == (int) s ? String.valueOf((int) s) : String.valueOf(s);
    }

    private void refresh() {
        AudioService s = AudioService.instance;
        if (s == null) {
            info.setText("Music is not playing");
            PlayerControls.setPlaying(playBtn, false);
            return;
        }
        if (!s.engineOk()) {
            DetailLog.toast(DetailLog.AUDIO, this, "The audio engine could not start on this phone", Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        String now = s.currentEntry();   // so that Play works again after Stop, however this screen was opened
        if (now != null) currentUri = now.startsWith("content://") ? Uri.parse(now) : Uri.fromFile(new File(now));
        PlayerControls.setPlaying(playBtn, s.isPlaying());
        String t = s.currentTitle();
        if (!t.equals(lastTitle)) {
            lastTitle = t;
            titleTv.setText(t);
            setTitle(t);
        }
        bar.setEnabled(s.length() > 0);
        bar.setMax((int) (s.length() / 1000));
        if (!bar.isAccessibilityFocused() && !bar.isPressed()) {   // no constant chatter in TalkBack
            bar.setProgress((int) (s.time() / 1000));
            bar.setContentDescription("Seek bar, position " + fmtTime(s.time()));
        }
        PlayerControls.setStep(rewBtn, fwdBtn, s.step() / 1000);
        StringBuilder sb = new StringBuilder();
        sb.append("Track ").append(s.index() + 1).append(" of ").append(s.count()).append(". ");
        sb.append(fmtTime(s.time())).append(" of ").append(s.length() > 0 ? fmtTime(s.length()) : "unknown").append(". ");
        sb.append("Speed ").append(fmtSpeed(s.speed())).append("x. ");
        sb.append("Repeat ").append(s.repeatMode() == 0 ? "off" : (s.repeatMode() == 1 ? "all" : "one track")).append(". ");
        sb.append("Shuffle ").append(s.isShuffle() ? "on" : "off").append(".");
        if (s.abA() >= 0) {
            sb.append(" Repeat part from ").append(fmtTime(s.abA()));
            if (s.abB() > s.abA()) sb.append(" to ").append(fmtTime(s.abB()));
            sb.append(".");
        }
        if (s.sleepLeftMinutes() > 0) sb.append(" Sleep timer: ").append(s.sleepLeftMinutes()).append(" min.");
        if (!sb.toString().contentEquals(info.getText())) info.setText(sb.toString());
    }

    // ------------------------------------------------------------------ starting

    private void startFrom(Uri uri) {
        currentUri = uri;
        File f = null;
        if ("file".equals(uri.getScheme()) && uri.getPath() != null) f = new File(uri.getPath());
        else if (uri.getScheme() == null) f = new File(uri.toString());
        Logger.log("Audio start: " + uri);
        boolean ext = getIntent().getBooleanExtra(ExternalSave.EXTRA_FROM_EXTERNAL, false);
        String extName = getIntent().getStringExtra(ExternalSave.EXTRA_NAME);
        try {
            if (f != null && f.isFile()) {
                AudioService.startFile(this, f, ext, extName);   // the service lists the other songs of the folder
            } else {
                ArrayList<String> entries = new ArrayList<String>();
                entries.add(uri.toString());
                AudioService.start(this, entries, 0, uri, ext, extName);
            }
        } catch (Throwable t) {
            Logger.log("Audio service start error", t);
            DetailLog.toast(DetailLog.AUDIO, this, "Music could not start", Toast.LENGTH_LONG).show();
        }
    }

    // ------------------------------------------------------------------ More

    private void showMore() {
        final AudioService s = AudioService.instance;
        if (s == null) {
            say("Music is not playing");
            return;
        }
        final List<String> labels = new ArrayList<String>();
        final List<Integer> ids = new ArrayList<Integer>();
        labels.add("Edit this audio in Media Studio"); ids.add(14);
        labels.add("Playback speed, now " + fmtSpeed(s.speed()) + "x"); ids.add(0);
        labels.add("Track list, jump to a track"); ids.add(1);
        labels.add("Repeat mode, now " + (s.repeatMode() == 0 ? "off" : (s.repeatMode() == 1 ? "all" : "one track"))); ids.add(2);
        labels.add(s.isShuffle() ? "Shuffle is on. Turn shuffle off" : "Shuffle is off. Turn shuffle on"); ids.add(3);
        labels.add("Equalizer"); ids.add(4);
        labels.add("Sleep timer"); ids.add(5);
        labels.add("Go to a time"); ids.add(6);
        labels.add("Repeat a part (A to B)"); ids.add(7);
        List<FmTrack> tr = s.audioTracks();
        if (tr != null && tr.size() > 1) { labels.add("Audio track"); ids.add(8); }
        labels.add("Volume boost, now " + PlayerPrefs.boostPercent(this) + " percent"); ids.add(12);
        labels.add("Back and Forward step, now " + s.step() / 1000 + " seconds"); ids.add(13);
        labels.add("Stop the music and close"); ids.add(11);
        new AlertDialog.Builder(this)
                .setTitle("More")
                .setItems(labels.toArray(new String[0]), Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        switch (ids.get(which)) {
                            case 14: editAudio(s); break;
                            case 0: showSpeed(s); break;
                            case 1: showTrackList(s); break;
                            case 2: showRepeat(s); break;
                            case 3: s.setShuffle(!s.isShuffle()); say(s.isShuffle() ? "Shuffle is on" : "Shuffle is off"); break;
                            case 4: showEqualizer(s); break;
                            case 5: showSleep(s); break;
                            case 6: goToTime(s); break;
                            case 7: showAb(s); break;
                            case 8: showAudioTracks(s); break;
                            case 12: pick(s, "Volume boost", new int[]{100, 150, 200, 250, 300}, " percent", true); break;
                            case 13: pick(s, "Back and Forward step", new int[]{5, 10, 15, 30, 60}, " seconds", false); break;
                            case 11: s.stopPlayback(); finish(); break;
                            default: break;
                        }
                    }
                }))
                .setNegativeButton("Close", null)
                .show();
    }

    /** Pauses the music and opens the track that is playing in the Media Studio editor. */
    private void editAudio(AudioService s) {
        String entry = s.currentEntry();
        if (entry == null) {
            say("Music is not playing");
            return;
        }
        DetailLog.add(DetailLog.AUDIO, "Edit audio: " + s.currentTitle());
        try {
            s.pause();
            Intent i = new Intent(this, StudioEditorActivity.class);
            if (entry.startsWith("content://")) {
                i.setData(Uri.parse(entry));   // a file of another app has no path
            } else {
                i.putExtra("path", entry);
            }
            startActivity(i);
        } catch (Throwable t) {
            Logger.log("Open editor error", t);
            say("The editor could not be opened");
        }
    }

    private void pick(final AudioService s, final String title, final int[] values, final String unit, final boolean boost) {
        final String[] labels = new String[values.length];
        for (int i = 0; i < values.length; i++) labels[i] = values[i] + unit;
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setItems(labels, Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (boost) s.setBoost(values[which]);
                        else PlayerPrefs.setSeekStepSec(AudioPlayerActivity.this, values[which]);
                        say(title + ": " + labels[which]);
                    }
                }))
                .setNegativeButton("Close", null)
                .show();
    }

    private void showSpeed(final AudioService s) {
        final String[] labels = new String[SPEEDS.length];
        int checked = 2;
        for (int i = 0; i < SPEEDS.length; i++) {
            labels[i] = fmtSpeed(SPEEDS[i]) + "x" + (SPEEDS[i] == 1f ? " (normal)" : "");
            if (SPEEDS[i] == s.speed()) checked = i;
        }
        new AlertDialog.Builder(this)
                .setTitle("Playback speed")
                .setSingleChoiceItems(labels, checked, Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        s.setSpeed(SPEEDS[which]);
                        d.dismiss();
                        say("Speed " + fmtSpeed(SPEEDS[which]) + "x");
                    }
                }))
                .setNegativeButton("Close", null)
                .show();
    }

    private void showTrackList(final AudioService s) {
        final int n = s.count();
        final String[] labels = new String[n];
        for (int i = 0; i < n; i++) labels[i] = (i + 1) + ". " + s.titleAt(i);
        new AlertDialog.Builder(this)
                .setTitle("Tracks")
                .setSingleChoiceItems(labels, s.index(), Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        s.jumpTo(which);
                        d.dismiss();
                    }
                }))
                .setNegativeButton("Close", null)
                .show();
    }

    private void showRepeat(final AudioService s) {
        final String[] labels = {"Repeat off", "Repeat all tracks", "Repeat this track"};
        new AlertDialog.Builder(this)
                .setTitle("Repeat mode")
                .setSingleChoiceItems(labels, s.repeatMode(), Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        s.setRepeatMode(which);
                        d.dismiss();
                        say(labels[which]);
                    }
                }))
                .setNegativeButton("Close", null)
                .show();
    }

    private void showEqualizer(final AudioService s) {
        int count = FmEqualizer.presetCount();
        final String[] labels = new String[count + 1];
        labels[0] = "Off";
        for (int i = 0; i < count; i++) labels[i + 1] = FmEqualizer.presetName(i);
        new AlertDialog.Builder(this)
                .setTitle("Equalizer")
                .setSingleChoiceItems(labels, s.eqPreset() + 1, Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        s.setEqPreset(which - 1);
                        d.dismiss();
                        say("Equalizer: " + labels[which]);
                    }
                }))
                .setNegativeButton("Close", null)
                .show();
    }

    private void showSleep(final AudioService s) {
        final String[] labels = {"15 minutes", "30 minutes", "45 minutes", "60 minutes", "90 minutes", "Turn off"};
        final int[] mins = {15, 30, 45, 60, 90, 0};
        new AlertDialog.Builder(this)
                .setTitle("Sleep timer")
                .setItems(labels, Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        s.setSleepMinutes(mins[which]);
                        say(mins[which] == 0 ? "Sleep timer is off" : "Music will pause in " + labels[which]);
                    }
                }))
                .setNegativeButton("Close", null)
                .show();
    }

    private void goToTime(final AudioService s) {
        FileOps.prompt(this, "Go to a time", "Minutes and seconds, for example 12:30", "", false, new FileOps.Input() {
            @Override public void ok(String text) {
                long ms = parseTime(text.trim());
                if (ms < 0) {
                    say("Please type a time like 12:30 or 1:05:00");
                    return;
                }
                if (s.length() > 0 && ms > s.length()) {
                    say("This track is only " + fmtTime(s.length()) + " long");
                    return;
                }
                s.seekTo(ms);
                say("Jumped to " + fmtTime(ms));
            }
        }, null);
    }

    private static long parseTime(String t) {
        try {
            String[] p = t.split(":");
            long total = 0;
            for (String x : p) total = total * 60 + Long.parseLong(x.trim());
            return total * 1000;
        } catch (Throwable e) {
            return -1;
        }
    }

    private void showAb(final AudioService s) {
        final String[] labels = {"Set the start (A) here", "Set the end (B) here and repeat", "Stop repeating"};
        new AlertDialog.Builder(this)
                .setTitle("Repeat a part")
                .setItems(labels, Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (which == 0) {
                            s.setA();
                            say("Start A is " + fmtTime(s.abA()));
                        } else if (which == 1) {
                            if (s.setB()) say("Repeating " + fmtTime(s.abA()) + " to " + fmtTime(s.abB()));
                            else say("Set the start A first, and B must come after A");
                        } else {
                            s.clearAb();
                            say("Repeat is off");
                        }
                    }
                }))
                .setNegativeButton("Close", null)
                .show();
    }

    private void showAudioTracks(final AudioService s) {
        final List<FmTrack> tracks = s.audioTracks();
        if (tracks == null || tracks.isEmpty()) {
            say("No audio tracks found");
            return;
        }
        final String[] labels = new String[tracks.size()];
        int checked = 0;
        for (int i = 0; i < labels.length; i++) {
            labels[i] = tracks.get(i).name;
            if (tracks.get(i).id == s.audioTrack()) checked = i;
        }
        new AlertDialog.Builder(this)
                .setTitle("Audio track")
                .setSingleChoiceItems(labels, checked, Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        s.setAudioTrack(tracks.get(which).id);
                        d.dismiss();
                        say("Selected: " + labels[which]);
                    }
                }))
                .setNegativeButton("Close", null)
                .show();
    }

    private void showDelay(final AudioService s) {
        final String[] labels = {"Earlier by 500 ms", "Earlier by 100 ms", "Later by 100 ms", "Later by 500 ms", "Reset to zero"};
        final long[] steps = {-500000, -100000, 100000, 500000, 0};
        new AlertDialog.Builder(this)
                .setTitle("Audio delay, now " + s.audioDelay() / 1000 + " ms")
                .setItems(labels, Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        long next = which == 4 ? 0 : s.audioDelay() + steps[which];
                        s.setAudioDelay(next);
                        say("Audio delay " + next / 1000 + " ms");
                    }
                }))
                .setNegativeButton("Close", null)
                .show();
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.post(ticker);
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(ticker);
    }

    /** Back: music of another app's file ("Open with") can be saved before it stops. */
    @Override
    public void onBackPressed() {
        final AudioService s = AudioService.instance;
        if (s != null && s.externalOrigin() != null) {
            ExternalSave.askOnExit(this, s.externalOrigin(), s.externalName(), new Runnable() {
                @Override public void run() {
                    AudioService x = AudioService.instance;
                    if (x != null) x.stopPlayback();
                    finish();
                }
            });
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        // leaving the player screen ends music that comes from another app's file ("Open with")
        AudioService svc = AudioService.instance;
        if (isFinishing() && svc != null && (svc.playingFromOtherApp() || svc.externalOrigin() != null)) {
            svc.stopPlayback();
        }
        super.onDestroy();
    }
}
