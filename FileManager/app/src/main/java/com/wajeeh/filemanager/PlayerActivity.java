package com.wajeeh.filemanager;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PictureInPictureParams;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.media.AudioManager;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.util.Rational;
import android.view.PixelCopy;
import android.view.Surface;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.wajeeh.fmengine.FmPlayer;
import com.wajeeh.fmengine.FmTrack;
import com.wajeeh.fmengine.FmVideoLayout;
import com.wajeeh.fmplayer.FmEqualizer;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Our own video player (our own engine, see the fmengine and fmplayer packages). Play / Pause, back and forward
 * 10 s, and More: speed, mute, loop, subtitles (inside the video or files), audio track, audio and subtitle delay,
 * subtitle text encoding, picture size, A-B repeat, sleep timer, equalizer, screenshot, Picture in Picture,
 * next / previous video of the folder, and it remembers where each video stopped.
 * Also opens audio / video sent from other apps ("Open with"). Music goes to the music player.
 */
public class PlayerActivity extends Activity {

    private static final float[] SPEEDS = {0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f, 3f, 4f};
    private static final int REQ_SUB = 6101;

    private static PlayerActivity current;

    private FmPlayer player;
    private FmVideoLayout videoLayout;
    private LinearLayout rootView;
    private Button playBtn;
    private TextView info;

    private Uri uri;
    private String shownName = "video";
    private String resumeKey = null;
    private float speed = 1f;
    private boolean looping = false;
    private boolean muted = false;
    private long length = 0;
    private long abA = -1, abB = -1;
    private long sleepAt = 0;
    private boolean wasPlaying = false;
    private boolean pausedByFocus = false;
    private boolean inPip = false;
    private int lastSubtitleTrack = -1;
    private int videoW = 0, videoH = 0;
    private long startMs = 0;

    private final List<String> playlist = new ArrayList<String>();
    private int playlistIndex = -1;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            tick();
            handler.postDelayed(this, 500);
        }
    };

    private AudioManager audio;
    private final AudioManager.OnAudioFocusChangeListener focusListener = new AudioManager.OnAudioFocusChangeListener() {
        @Override public void onAudioFocusChange(int change) {
            if (player == null) return;
            if (change == AudioManager.AUDIOFOCUS_LOSS) {
                if (player.isPlaying()) player.pause();
                pausedByFocus = false;
            } else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                if (player.isPlaying()) {
                    player.pause();
                    pausedByFocus = true;
                }
            } else if (change == AudioManager.AUDIOFOCUS_GAIN) {
                if (pausedByFocus) {
                    pausedByFocus = false;
                    player.play();   // a short interruption (a call, a notification sound) is over
                }
            }
        }
    };
    private final BroadcastReceiver noisy = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (player != null && player.isPlaying()) player.pause();   // headphones were unplugged
        }
    };
    private boolean noisyRegistered = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Uri u = getIntent().getData();
        if (u == null) {
            try {
                u = (Uri) getIntent().getParcelableExtra(Intent.EXTRA_STREAM);
            } catch (Throwable ignored) {
            }
        }
        if (u == null) {
            Toast.makeText(this, "No file to play", Toast.LENGTH_LONG).show();
            Logger.log("PlayerActivity started without a file");
            finish();
            return;
        }
        uri = u;
        // music has its own screen with a notification and background play
        if (!isVideoUri(uri) && isAudioUri(uri)) {
            Intent i = new Intent(this, AudioPlayerActivity.class);
            i.setData(uri);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(i);
            finish();
            return;
        }
        // a new file was opened: stop whatever was playing before
        if (current != null && current != this) {
            current.stopAndRelease();
            current.finish();
        }
        current = this;
        Logger.log("Play: " + uri + " (type " + getIntent().getType() + ")");
        shownName = displayName(uri);
        setTitle(shownName);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        audio = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        setVolumeControlStream(AudioManager.STREAM_MUSIC);   // the volume keys change the video sound
        buildFolderPlaylist();
        buildScreen();
        startEngine();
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

        playBtn = makeButton("Pause");
        root.addView(playBtn, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Button rew = makeButton("Back 10 s");
        Button fwd = makeButton("Forward 10 s");
        row.addView(rew, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(fwd, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(row, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        Button more = makeButton("More");
        root.addView(more, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        if (playlist.size() > 1) {
            LinearLayout row2 = new LinearLayout(this);
            row2.setOrientation(LinearLayout.HORIZONTAL);
            Button prev = makeButton("Previous video");
            Button next = makeButton("Next video");
            row2.addView(prev, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            row2.addView(next, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            root.addView(row2, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            prev.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { playNeighbour(-1); }
            });
            next.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { playNeighbour(1); }
            });
        }

        info = new TextView(this);
        info.setTextSize(16);
        info.setPadding(pad, pad, pad, pad);
        root.addView(info, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        videoLayout = new FmVideoLayout(this);
        videoLayout.setMode(PlayerPrefs.pictureMode(this));
        videoLayout.getSubtitleView().setAccessibilityLiveRegion(
                PlayerPrefs.subtitlesAloud(this) ? View.ACCESSIBILITY_LIVE_REGION_POLITE : View.ACCESSIBILITY_LIVE_REGION_NONE);
        root.addView(videoLayout, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        rootView = root;
        setContentView(root);

        playBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { togglePlay(); }
        });
        rew.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { seekBy(-10000); }
        });
        fwd.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { seekBy(10000); }
        });
        more.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showMore(); }
        });
    }

    private void say(String text) {
        try {
            info.announceForAccessibility(text);
        } catch (Throwable ignored) {
        }
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
    }

    // ------------------------------------------------------------------ engine

    private void startEngine() {
        try {
            player = new FmPlayer(this);
            player.setPreferHardware(PlayerPrefs.hardwareDecoding(this));
            player.setSubtitleEncoding(PlayerPrefs.subEncoding(this));
            player.setListener(new FmPlayer.Listener() {
                @Override public void onPrepared(long lengthMs) {
                    length = lengthMs;
                    if (startMs > 0 && length > 0 && startMs > length - 10000) player.seekTo(0);
                    else if (startMs > 0) say("Continuing from " + fmtTime(startMs) + ". Use More, Start from the beginning, to restart");
                    if (speed != 1f) player.setSpeed(speed);
                }

                @Override public void onPlayingChanged(boolean playing) {
                    playBtn.setText(playing ? "Pause" : "Play");
                }

                @Override public void onEnded() {
                    playBtn.setText("Play");
                    PlayerPrefs.setResume(PlayerActivity.this, resumeKey == null ? "" : resumeKey, 0);
                    if (looping) {
                        player.seekTo(0);
                        player.play();
                    } else if (playlist.size() > 1 && playlistIndex < playlist.size() - 1) {
                        playNeighbour(1);
                    }
                }

                @Override public void onError(String message) {
                    Logger.log("Player error for " + uri + ": " + message);
                    Toast.makeText(PlayerActivity.this, "Cannot play this file: " + message, Toast.LENGTH_LONG).show();
                }

                @Override public void onMessage(String message) {
                    say(message);
                }

                @Override public void onVideoSize(int w, int h) {
                    videoW = w;
                    videoH = h;
                    videoLayout.setVideoSize(w, h);
                }

                @Override public void onSubtitle(String text) {
                    videoLayout.setSubtitle(text);
                }

                @Override public void onTracksChanged() {
                }
            });
            videoLayout.setSurfaceListener(new FmVideoLayout.SurfaceListener() {
                @Override public void surfaceReady(Surface s) {
                    if (player != null) player.setSurface(s);
                }

                @Override public void surfaceGone() {
                    if (player != null) player.setSurface(null);
                }
            });
            loadMedia(true);
        } catch (Throwable t) {
            Logger.log("Player init error", t);
            Toast.makeText(this, "Player could not start", Toast.LENGTH_LONG).show();
        }
    }

    private void loadMedia(boolean play) {
        if (player == null) return;
        startMs = 0;
        if (resumeKey != null) {
            long pos = PlayerPrefs.getResume(this, resumeKey);
            if (pos > 5000) startMs = pos;
        }
        length = 0;
        lastSubtitleTrack = -1;
        videoLayout.setSubtitle(null);
        requestFocus();
        player.open(uri, startMs);
        if (play) player.play();
    }

    private void requestFocus() {
        try {
            audio.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ controls

    private void togglePlay() {
        if (player == null) return;
        if (player.isPlaying()) {
            player.pause();
        } else {
            requestFocus();
            player.play();
        }
    }

    private void seekBy(long delta) {
        if (player == null) return;
        long t = player.getTimeMs() + delta;
        if (t < 0) t = 0;
        if (length > 0 && t > length) t = length;
        player.seekTo(t);
    }

    private void tick() {
        if (player == null) return;
        long now = player.getTimeMs();
        if (abA >= 0 && abB > abA && now >= abB) player.seekTo(abA);
        if (sleepAt > 0 && System.currentTimeMillis() >= sleepAt) {
            sleepAt = 0;
            if (player.isPlaying()) player.pause();
            say("Sleep timer: playback paused");
        }
        info.setText(infoText(now));
    }

    private String infoText(long now) {
        StringBuilder sb = new StringBuilder();
        sb.append("Speed ").append(fmtSpeed(speed)).append("x, ").append(fmtTime(now))
                .append(" of ").append(length > 0 ? fmtTime(length) : "unknown");
        if (playlist.size() > 1) sb.append(". Video ").append(playlistIndex + 1).append(" of ").append(playlist.size());
        if (abA >= 0) {
            sb.append(". Repeat A ").append(fmtTime(abA));
            if (abB > abA) sb.append(" to B ").append(fmtTime(abB));
        }
        if (sleepAt > 0) {
            long left = Math.max(0, (sleepAt - System.currentTimeMillis()) / 60000);
            sb.append(". Sleep in ").append(left + 1).append(" min");
        }
        return sb.toString();
    }

    private String fmtSpeed(float s) {
        return s == (int) s ? String.valueOf((int) s) : String.valueOf(s);
    }

    private static String fmtTime(long ms) {
        long s = Math.max(0, ms) / 1000;
        long h = s / 3600, m = (s % 3600) / 60, sec = s % 60;
        return h > 0 ? String.format(Locale.US, "%d:%02d:%02d", h, m, sec)
                : String.format(Locale.US, "%d:%02d", m, sec);
    }

    // ------------------------------------------------------------------ folder playlist

    private void buildFolderPlaylist() {
        File f = null;
        if ("file".equals(uri.getScheme()) && uri.getPath() != null) f = new File(uri.getPath());
        else if (uri.getScheme() == null) f = new File(uri.toString());
        if (f == null || !f.isFile()) return;
        resumeKey = f.getAbsolutePath() + "|" + f.length();
        File dir = f.getParentFile();
        if (dir == null) return;
        File[] all = dir.listFiles();
        if (all == null) return;
        List<File> vids = new ArrayList<File>();
        for (File x : all) if (x.isFile() && Util.isVideo(x)) vids.add(x);
        Collections.sort(vids, new Comparator<File>() {
            @Override public int compare(File a, File b) {
                return a.getName().compareToIgnoreCase(b.getName());
            }
        });
        for (File x : vids) playlist.add(x.getAbsolutePath());
        playlistIndex = playlist.indexOf(f.getAbsolutePath());
        if (playlistIndex < 0) playlist.clear();
    }

    private void playNeighbour(int delta) {
        if (playlist.size() < 2 || player == null) return;
        int n = playlistIndex + delta;
        if (n < 0 || n >= playlist.size()) {
            say(delta < 0 ? "This is the first video" : "This is the last video");
            return;
        }
        saveResume();
        playlistIndex = n;
        File f = new File(playlist.get(n));
        uri = Uri.fromFile(f);
        shownName = f.getName();
        resumeKey = f.getAbsolutePath() + "|" + f.length();
        setTitle(shownName);
        abA = -1;
        abB = -1;
        videoW = 0;
        videoH = 0;
        loadMedia(true);
        say("Playing " + shownName);
    }

    // ------------------------------------------------------------------ More

    private void showMore() {
        if (player == null) return;
        final List<String> labels = new ArrayList<String>();
        final List<Integer> ids = new ArrayList<Integer>();
        labels.add("Playback speed, now " + fmtSpeed(speed) + "x"); ids.add(0);
        labels.add(muted ? "Unmute. The sound is off now" : "Mute. The sound is on now"); ids.add(9);
        labels.add(looping ? "Loop is on. Turn loop off" : "Loop is off. Turn loop on"); ids.add(10);
        boolean subsNow = player.getSubtitleTrack() >= 0;
        labels.add(subsNow ? "Subtitles are on. Turn subtitles off" : "Subtitles are off. Turn subtitles on"); ids.add(17);
        if (player.hasVideo()) { labels.add("Screenshot of this moment"); ids.add(18); }
        if (pipSupported()) { labels.add("Picture in Picture"); ids.add(13); }
        labels.add("Audio track"); ids.add(1);
        labels.add("Subtitle track"); ids.add(2);
        labels.add("Load a subtitle file"); ids.add(3);
        labels.add("Audio delay, now " + player.getAudioDelayMs() + " ms"); ids.add(4);
        labels.add("Subtitle delay, now " + player.getSubtitleDelayMs() + " ms"); ids.add(5);
        labels.add("Subtitle text encoding (for Urdu and Arabic subtitles), now " + encodingName(PlayerPrefs.subEncoding(this))); ids.add(19);
        labels.add(PlayerPrefs.subtitlesAloud(this)
                ? "Subtitles are read aloud by the screen reader. Turn this off"
                : "Subtitles are not read aloud. Turn this on"); ids.add(20);
        labels.add("Go to a time"); ids.add(6);
        labels.add("Start from the beginning"); ids.add(7);
        if (player.hasVideo()) { labels.add("Picture size (aspect ratio)"); ids.add(8); }
        labels.add("Repeat a part (A to B)"); ids.add(11);
        labels.add("Sleep timer"); ids.add(12);
        labels.add("Equalizer"); ids.add(21);
        if (player.hasVideo()) {
            labels.add(PlayerPrefs.hardwareDecoding(this)
                    ? "Hardware decoding is on. Turn it off if the picture is wrong"
                    : "Hardware decoding is off. Turn it on for smoother video");
            ids.add(14);
        }
        labels.add("Video information"); ids.add(15);
        new AlertDialog.Builder(this)
                .setTitle("More")
                .setItems(labels.toArray(new String[0]), new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        switch (ids.get(which)) {
                            case 0: showSpeed(); break;
                            case 1: showAudioTracks(); break;
                            case 2: showSubtitleTracks(); break;
                            case 3: pickSubtitleFile(); break;
                            case 4: showDelay(true); break;
                            case 5: showDelay(false); break;
                            case 6: goToTime(); break;
                            case 7: restart(); break;
                            case 8: showAspect(); break;
                            case 9: toggleMute(); break;
                            case 10: looping = !looping; say(looping ? "Loop is on" : "Loop is off"); break;
                            case 11: showAb(); break;
                            case 12: showSleep(); break;
                            case 13: enterPip(); break;
                            case 14: toggleHardware(); break;
                            case 15: showVideoInfo(); break;
                            case 17: toggleSubtitles(); break;
                            case 18: takeScreenshot(); break;
                            case 19: showSubEncoding(); break;
                            case 20: toggleSubtitlesAloud(); break;
                            case 21: showEqualizer(); break;
                            default: break;
                        }
                    }
                })
                .setNegativeButton("Close", null)
                .show();
    }

    private void showSpeed() {
        final String[] labels = new String[SPEEDS.length];
        int checked = 0;
        for (int i = 0; i < SPEEDS.length; i++) {
            labels[i] = fmtSpeed(SPEEDS[i]) + "x" + (SPEEDS[i] == 1f ? " (normal)" : "");
            if (SPEEDS[i] == speed) checked = i;
        }
        new AlertDialog.Builder(this)
                .setTitle("Playback speed")
                .setSingleChoiceItems(labels, checked, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        speed = SPEEDS[which];
                        if (player != null) player.setSpeed(speed);
                        d.dismiss();
                        say("Speed " + fmtSpeed(speed) + "x");
                    }
                })
                .setNegativeButton("Close", null)
                .show();
    }

    private void showAudioTracks() {
        if (player == null) return;
        final List<FmTrack> tracks = player.getAudioTracks();
        if (tracks.isEmpty()) {
            say("No audio tracks found");
            return;
        }
        final String[] labels = new String[tracks.size()];
        int checked = 0;
        for (int i = 0; i < labels.length; i++) {
            labels[i] = tracks.get(i).name;
            if (tracks.get(i).id == player.getAudioTrack()) checked = i;
        }
        new AlertDialog.Builder(this)
                .setTitle("Audio track")
                .setSingleChoiceItems(labels, checked, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (player == null) return;
                        player.setAudioTrack(tracks.get(which).id);
                        d.dismiss();
                        say("Selected: " + labels[which]);
                    }
                })
                .setNegativeButton("Close", null)
                .show();
    }

    private void showSubtitleTracks() {
        if (player == null) return;
        final List<FmTrack> tracks = player.getSubtitleTracks();
        if (tracks.isEmpty()) {
            say("No subtitles in this video. Use Load a subtitle file.");
            return;
        }
        final String[] labels = new String[tracks.size() + 1];
        labels[0] = "Subtitles off";
        int checked = 0;
        for (int i = 0; i < tracks.size(); i++) {
            labels[i + 1] = tracks.get(i).name;
            if (tracks.get(i).id == player.getSubtitleTrack()) checked = i + 1;
        }
        new AlertDialog.Builder(this)
                .setTitle("Subtitles")
                .setSingleChoiceItems(labels, checked, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (player == null) return;
                        if (which == 0) {
                            lastSubtitleTrack = player.getSubtitleTrack() >= 0 ? player.getSubtitleTrack() : lastSubtitleTrack;
                            player.setSubtitleTrack(-1);
                            videoLayout.setSubtitle(null);
                        } else {
                            player.setSubtitleTrack(tracks.get(which - 1).id);
                        }
                        d.dismiss();
                        say("Selected: " + labels[which]);
                    }
                })
                .setNegativeButton("Close", null)
                .show();
    }

    private void pickSubtitleFile() {
        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
        i.setType("*/*");
        i.addCategory(Intent.CATEGORY_OPENABLE);
        try {
            startActivityForResult(Intent.createChooser(i, "Choose a subtitle file (srt, ass, vtt ...)"), REQ_SUB);
        } catch (Throwable t) {
            say("No app found to choose files");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_SUB || resultCode != RESULT_OK || data == null || data.getData() == null || player == null) return;
        try {
            Uri u = data.getData();
            String name = displayName(u);
            InputStream in = getContentResolver().openInputStream(u);
            if (in == null) throw new java.io.IOException("Cannot read the file");
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            try {
                byte[] b = new byte[16384];
                int n;
                while ((n = in.read(b)) > 0 && bo.size() < 8 * 1024 * 1024) bo.write(b, 0, n);
            } finally {
                in.close();
            }
            int id = player.addSubtitleFile(name, bo.toByteArray());
            if (id < 0) {
                say("This file has no subtitles that can be read");
                return;
            }
            player.setSubtitleTrack(id);
            say("Subtitle file added: " + name);
        } catch (Throwable t) {
            Logger.log("Add subtitle error", t);
            say("Could not add this subtitle file");
        }
    }

    private void showDelay(final boolean audioDelay) {
        if (player == null) return;
        final String[] labels = {"Earlier by 500 ms", "Earlier by 100 ms", "Later by 100 ms", "Later by 500 ms", "Reset to zero"};
        final long[] steps = {-500, -100, 100, 500, 0};
        long nowDelay = audioDelay ? player.getAudioDelayMs() : player.getSubtitleDelayMs();
        new AlertDialog.Builder(this)
                .setTitle((audioDelay ? "Audio delay, now " : "Subtitle delay, now ") + nowDelay + " ms")
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (player == null) return;
                        long now = audioDelay ? player.getAudioDelayMs() : player.getSubtitleDelayMs();
                        long next = which == 4 ? 0 : now + steps[which];
                        if (audioDelay) player.setAudioDelayMs(next);
                        else player.setSubtitleDelayMs(next);
                        say((audioDelay ? "Audio delay " : "Subtitle delay ") + next + " ms");
                    }
                })
                .setNegativeButton("Close", null)
                .show();
    }

    private void goToTime() {
        FileOps.prompt(this, "Go to a time", "Minutes and seconds, for example 12:30", "", false, new FileOps.Input() {
            @Override public void ok(String text) {
                long ms = parseTime(text.trim());
                if (ms < 0 || player == null) {
                    say("Please type a time like 12:30 or 1:05:00");
                    return;
                }
                if (length > 0 && ms > length) ms = length;
                player.seekTo(ms);
                say("Jumped to " + fmtTime(ms));
            }
        }, null);
    }

    private static long parseTime(String s) {
        try {
            String[] p = s.split(":");
            long total = 0;
            for (String x : p) total = total * 60 + Long.parseLong(x.trim());
            if (p.length == 1) total = Long.parseLong(p[0].trim());   // plain seconds
            return total * 1000;
        } catch (Throwable t) {
            return -1;
        }
    }

    private void restart() {
        if (player == null) return;
        player.seekTo(0);
        PlayerPrefs.setResume(this, resumeKey == null ? "" : resumeKey, 0);
        say("Starting from the beginning");
    }

    private void toggleSubtitles() {
        if (player == null) return;
        int now = player.getSubtitleTrack();
        if (now >= 0) {
            lastSubtitleTrack = now;
            player.setSubtitleTrack(-1);
            videoLayout.setSubtitle(null);
            say("Subtitles are off");
            return;
        }
        List<FmTrack> tracks = player.getSubtitleTracks();
        int pick = -1;
        if (lastSubtitleTrack >= 0) pick = lastSubtitleTrack;
        else if (!tracks.isEmpty()) pick = tracks.get(0).id;
        if (pick < 0) {
            say("There are no subtitles in this video. Use Load a subtitle file.");
            return;
        }
        player.setSubtitleTrack(pick);
        say("Subtitles are on");
    }

    private void toggleSubtitlesAloud() {
        boolean now = !PlayerPrefs.subtitlesAloud(this);
        PlayerPrefs.setSubtitlesAloud(this, now);
        videoLayout.getSubtitleView().setAccessibilityLiveRegion(
                now ? View.ACCESSIBILITY_LIVE_REGION_POLITE : View.ACCESSIBILITY_LIVE_REGION_NONE);
        say(now ? "Subtitles are read aloud by the screen reader" : "Subtitles are not read aloud");
    }

    private void showEqualizer() {
        if (player == null) return;
        int count = FmEqualizer.presetCount();
        final String[] labels = new String[count + 1];
        labels[0] = "Off";
        for (int i = 0; i < count; i++) labels[i + 1] = FmEqualizer.presetName(i);
        new AlertDialog.Builder(this)
                .setTitle("Equalizer")
                .setSingleChoiceItems(labels, player.getEqPreset() + 1, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (player != null) player.setEqPreset(which - 1);
                        d.dismiss();
                        say("Equalizer: " + labels[which]);
                    }
                })
                .setNegativeButton("Close", null)
                .show();
    }

    // ------------------------------------------------------------------ screenshot

    private void takeScreenshot() {
        if (player == null || !player.hasVideo()) return;
        SurfaceView sv = videoLayout.getVideoSurfaceView();
        if (sv == null || sv.getWidth() <= 0 || sv.getHeight() <= 0 || videoW <= 0) {
            say("There is no video picture to capture");
            return;
        }
        int w = sv.getWidth(), h = sv.getHeight();
        int max = 2048;
        if (Math.max(w, h) > max) {
            float f = max / (float) Math.max(w, h);
            w = Math.max(1, Math.round(w * f));
            h = Math.max(1, Math.round(h * f));
        }
        final long pos = player.getTimeMs();
        try {
            final Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            PixelCopy.request(sv, bmp, new PixelCopy.OnPixelCopyFinishedListener() {
                @Override public void onPixelCopyFinished(int result) {
                    if (result == PixelCopy.SUCCESS) {
                        saveShot(bmp, pos);
                    } else {
                        Logger.log("Screenshot failed, PixelCopy result " + result);
                        say("Screenshot could not be taken. Try turning hardware decoding off in More.");
                    }
                }
            }, handler);
        } catch (Throwable t) {
            Logger.log("Screenshot error", t);
            say("Screenshot could not be taken");
        }
    }

    private void saveShot(final Bitmap bmp, final long pos) {
        new Thread(new Runnable() {
            @Override public void run() {
                String msg;
                try {
                    File dir = new File(Environment.getExternalStoragePublicDirectory(
                            Environment.DIRECTORY_PICTURES), "Video Screenshots");
                    if (!dir.exists()) dir.mkdirs();
                    String base = shownName;
                    int i = base.lastIndexOf('.');
                    if (i > 0) base = base.substring(0, i);
                    base = base.replaceAll("[\\\\/:*?\"<>|]", "_");
                    long s = pos / 1000;
                    String stamp = (s / 60) + "m" + String.format(Locale.US, "%02d", s % 60)
                            + "s" + String.format(Locale.US, "%03d", pos % 1000) + "ms";
                    File out = Util.uniqueFile(dir, base + "_" + stamp + ".png");
                    FileOutputStream fo = new FileOutputStream(out);
                    try {
                        bmp.compress(Bitmap.CompressFormat.PNG, 100, fo);
                    } finally {
                        fo.close();
                    }
                    MediaScannerConnection.scanFile(PlayerActivity.this,
                            new String[]{out.getAbsolutePath()}, null, null);
                    Util.changeStamp = System.currentTimeMillis();
                    Logger.log("Screenshot saved: " + out.getAbsolutePath());
                    msg = "Screenshot saved: " + out.getName() + " in Pictures, Video Screenshots";
                } catch (Throwable t) {
                    Logger.log("Screenshot save error", t);
                    msg = "Screenshot could not be saved";
                }
                final String m = msg;
                runOnUiThread(new Runnable() {
                    @Override public void run() { say(m); }
                });
            }
        }).start();
    }

    // ------------------------------------------------------------------ encoding, aspect, mute, A-B, sleep, hardware, info

    private static final String[] ENC_LABELS = {"Automatic", "UTF-8", "Windows-1256 (Arabic, Urdu)",
            "Windows-1252 (Western European)", "UTF-16"};
    private static final String[] ENC_VALUES = {"", "UTF-8", "Windows-1256", "Windows-1252", "UTF-16"};

    private static String encodingName(String value) {
        for (int i = 0; i < ENC_VALUES.length; i++) if (ENC_VALUES[i].equals(value)) return ENC_LABELS[i];
        return value;
    }

    /** Subtitle files saved in an old code page show wrong letters; choosing the right encoding fixes them at once. */
    private void showSubEncoding() {
        int checked = 0;
        String cur = PlayerPrefs.subEncoding(this);
        for (int i = 0; i < ENC_VALUES.length; i++) if (ENC_VALUES[i].equals(cur)) checked = i;
        new AlertDialog.Builder(this)
                .setTitle("Subtitle text encoding")
                .setSingleChoiceItems(ENC_LABELS, checked, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        PlayerPrefs.setSubEncoding(PlayerActivity.this, ENC_VALUES[which]);
                        if (player != null) player.setSubtitleEncoding(ENC_VALUES[which]);
                        d.dismiss();
                        say("Subtitle encoding: " + ENC_LABELS[which]);
                    }
                })
                .setNegativeButton("Close", null)
                .show();
    }

    private void showAspect() {
        final String[] labels = {"Best fit", "Fit the screen", "Fill the screen (may crop)", "16 to 9", "4 to 3", "Original size"};
        new AlertDialog.Builder(this)
                .setTitle("Picture size")
                .setSingleChoiceItems(labels, videoLayout.getMode(), new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        videoLayout.setMode(which);
                        PlayerPrefs.setPictureMode(PlayerActivity.this, which);
                        d.dismiss();
                        say(labels[which]);
                    }
                })
                .setNegativeButton("Close", null)
                .show();
    }

    private void toggleMute() {
        if (player == null) return;
        muted = !muted;
        player.setVolume(muted ? 0f : 1f);
        say(muted ? "Muted" : "Sound is on");
    }

    private void showAb() {
        if (player == null) return;
        final String[] labels = {"Set the start (A) here", "Set the end (B) here and repeat", "Stop repeating"};
        new AlertDialog.Builder(this)
                .setTitle("Repeat a part")
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (player == null) return;
                        long now = player.getTimeMs();
                        if (which == 0) {
                            abA = now;
                            abB = -1;
                            say("Start A is " + fmtTime(abA));
                        } else if (which == 1) {
                            if (abA < 0) {
                                say("Set the start A first");
                            } else if (now <= abA) {
                                say("B must come after A");
                            } else {
                                abB = now;
                                say("Repeating " + fmtTime(abA) + " to " + fmtTime(abB));
                            }
                        } else {
                            abA = -1;
                            abB = -1;
                            say("Repeat is off");
                        }
                    }
                })
                .setNegativeButton("Close", null)
                .show();
    }

    private void showSleep() {
        final String[] labels = {"15 minutes", "30 minutes", "45 minutes", "60 minutes", "90 minutes", "Turn off"};
        final int[] mins = {15, 30, 45, 60, 90, 0};
        new AlertDialog.Builder(this)
                .setTitle("Sleep timer")
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (mins[which] == 0) {
                            sleepAt = 0;
                            say("Sleep timer is off");
                        } else {
                            sleepAt = System.currentTimeMillis() + mins[which] * 60000L;
                            say("Playback will pause in " + labels[which]);
                        }
                    }
                })
                .setNegativeButton("Close", null)
                .show();
    }

    private void toggleHardware() {
        boolean now = !PlayerPrefs.hardwareDecoding(this);
        PlayerPrefs.setHardwareDecoding(this, now);
        if (player != null) player.setPreferHardware(now);
        say(now ? "Hardware decoding is on" : "Hardware decoding is off");
    }

    private void showVideoInfo() {
        StringBuilder sb = new StringBuilder();
        sb.append("Name: ").append(shownName).append("\n");
        sb.append("Length: ").append(length > 0 ? fmtTime(length) : "unknown").append("\n");
        if (player != null) {
            sb.append(player.getInfo());
            sb.append("Audio tracks: ").append(player.getAudioTracks().size()).append("\n");
            sb.append("Subtitle tracks: ").append(player.getSubtitleTracks().size()).append("\n");
        }
        sb.append("Decoder: ").append(PlayerPrefs.hardwareDecoding(this) ? "hardware when possible" : "software");
        new AlertDialog.Builder(this).setTitle("Video information").setMessage(sb.toString())
                .setPositiveButton("Close", null).show();
    }

    // ------------------------------------------------------------------ picture in picture

    private boolean pipSupported() {
        return Build.VERSION.SDK_INT >= 26
                && getPackageManager().hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE);
    }

    private void enterPip() {
        if (!pipSupported()) {
            say("Picture in Picture is not supported on this phone");
            return;
        }
        try {
            PictureInPictureParams.Builder b = new PictureInPictureParams.Builder();
            if (videoW > 0 && videoH > 0) {
                float r = videoW / (float) videoH;
                if (r > 2.39f) b.setAspectRatio(new Rational(239, 100));
                else if (r < 0.42f) b.setAspectRatio(new Rational(42, 100));
                else b.setAspectRatio(new Rational(videoW, videoH));
            }
            enterPictureInPictureMode(b.build());
        } catch (Throwable t) {
            Logger.log("PiP error", t);
            say("Picture in Picture could not start");
        }
    }

    /** In the small PiP window only the video picture is shown; the buttons come back afterwards. */
    @Override
    public void onPictureInPictureModeChanged(boolean pip, Configuration newConfig) {
        super.onPictureInPictureModeChanged(pip, newConfig);
        inPip = pip;
        if (rootView == null) return;
        for (int i = 0; i < rootView.getChildCount(); i++) {
            View c = rootView.getChildAt(i);
            if (c == videoLayout) continue;
            if (pip) {
                c.setTag(c.getVisibility());
                c.setVisibility(View.GONE);
            } else {
                Object t = c.getTag();
                if (t instanceof Integer) c.setVisibility((Integer) t);
            }
        }
    }

    // ------------------------------------------------------------------ helpers / lifecycle

    private boolean isVideoUri(Uri u) {
        String t = getIntent().getType();
        if (t == null) {
            try {
                t = getContentResolver().getType(u);
            } catch (Throwable ignored) {
            }
        }
        if (t != null) {
            if (t.startsWith("video/")) return true;
            if (t.startsWith("audio/")) return false;
        }
        String name = u.getLastPathSegment();
        return name != null && Util.VIDEO.contains(Util.ext(name));
    }

    private boolean isAudioUri(Uri u) {
        String t = getIntent().getType();
        if (t == null) {
            try {
                t = getContentResolver().getType(u);
            } catch (Throwable ignored) {
            }
        }
        if (t != null && t.startsWith("audio/")) return true;
        String name = u.getLastPathSegment();
        return name != null && Util.AUDIO.contains(Util.ext(name));
    }

    private String displayName(Uri u) {
        try {
            if ("content".equals(u.getScheme())) {
                Cursor c = getContentResolver().query(u, null, null, null, null);
                if (c != null) {
                    try {
                        int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                        if (idx >= 0 && c.moveToFirst()) {
                            String n = c.getString(idx);
                            if (n != null) return n;
                        }
                    } finally {
                        c.close();
                    }
                }
            }
            String last = u.getLastPathSegment();
            if (last != null) return last;
        } catch (Throwable ignored) {
        }
        return "Video";
    }

    private void saveResume() {
        if (resumeKey == null || player == null) return;
        long t = player.getTimeMs();
        boolean nearEnd = length > 0 && t > length - 10000;
        if (t <= 0 && startMs > 0 && length == 0) return;   // not started yet: keep the old position
        PlayerPrefs.setResume(this, resumeKey, nearEnd ? 0 : t);
    }

    private void stopAndRelease() {
        handler.removeCallbacks(ticker);
        try {
            audio.abandonAudioFocus(focusListener);
        } catch (Throwable ignored) {
        }
        if (player != null) {
            try {
                saveResume();
                player.release();
            } catch (Throwable t) {
                Logger.log("Player release error", t);
            }
            player = null;
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (!noisyRegistered) {
            registerReceiver(noisy, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
            noisyRegistered = true;
        }
        handler.removeCallbacks(ticker);
        handler.post(ticker);   // also keeps A-B repeat and the sleep timer working in Picture in Picture
        if (wasPlaying && player != null) {
            wasPlaying = false;
            player.play();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        saveResume();
    }

    @Override
    protected void onStop() {
        super.onStop();
        handler.removeCallbacks(ticker);
        saveResume();
        if (player != null && player.isPlaying()) {
            wasPlaying = true;
            player.pause();
        }
        if (noisyRegistered) {
            try {
                unregisterReceiver(noisy);
            } catch (Throwable ignored) {
            }
            noisyRegistered = false;
        }
    }

    @Override
    protected void onDestroy() {
        stopAndRelease();
        if (current == this) current = null;
        super.onDestroy();
    }
}
