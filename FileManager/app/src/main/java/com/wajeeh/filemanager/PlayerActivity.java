package com.wajeeh.filemanager;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PictureInPictureParams;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.view.ViewGroup;
import android.content.ComponentName;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.MediaScannerConnection;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.util.Rational;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.PixelCopy;
import android.view.ViewConfiguration;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.widget.SeekBar;
import android.view.Surface;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.wajeeh.fmengine.FmChapters;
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

    // "Open with": the file belongs to another app. Playing goes on with the screen off, and Back offers Save.
    private boolean external = false;
    private Uri originUri = null;
    private String originName = null;
    private String keepToken = null;

    // seek bar, gestures, full screen, session
    private static final int SEEK_MAX = 10000;
    private static final int[] BOOSTS = {100, 125, 150, 200, 250, 300};
    private static final int[] STEPS = {5, 10, 15, 30, 60, 120};
    private static final int[] SUB_SP = {16, 20, 26, 34};
    private static final String[] SUB_SIZE_NAMES = {"Small", "Medium", "Large", "Extra large"};
    private static final int[] SUB_COLORS = {0xFFFFFFFF, 0xFFFFEB3B, 0xFF00E5FF, 0xFF76FF03};
    private static final String[] SUB_COLOR_NAMES = {"White", "Yellow", "Cyan", "Green"};
    private static final int[] SUB_BG = {0x00000000, 0x66000000, 0xFF000000};
    private static final String[] SUB_BG_NAMES = {"No background", "Dim background", "Solid black background"};
    private static final String[] ROTATION_NAMES = {"Automatic", "Landscape", "Portrait"};
    private static final int[] ROTATION_VALUES = {
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT};

    private SeekBar seekBar;
    private boolean seekDragging = false;
    private long lastSeekDescAt = -100000;
    private Button rewBtn, fwdBtn;
    private LinearLayout frameRow, chapterRow;
    private boolean haveChapters = false;
    private int lastChapter = -1;
    private FrameLayout videoFrame;
    private TextView overlay;
    private boolean fullscreen = false;
    private boolean controlsShown = false;
    private boolean sleepAtEnd = false;
    private boolean triedSoftware = false;
    private boolean ducked = false;
    private MediaSession session;
    private long lastSessionAt = 0;

    // touch gestures on the picture
    private static final int G_NONE = 0, G_VOLUME = 1, G_BRIGHT = 2, G_SEEK = 3, G_FAST = 4;
    private int gMode = G_NONE;
    private boolean gMoved = false;
    private float gDownX, gDownY, gStartBright;
    private int gStartVol;
    private long gStartPos, gPreviewPos, lastTapTime = 0;
    private float gSavedSpeed = 1f;
    private final Runnable longPress = new Runnable() {
        @Override public void run() {
            if (gMode == G_NONE && !gMoved && player != null) {
                gMode = G_FAST;
                gSavedSpeed = speed;
                player.setSpeed(2f);
                showOverlay("Double speed while you hold");
            }
        }
    };
    private final Runnable singleTap = new Runnable() {
        @Override public void run() {
            if (videoFrame != null) videoFrame.performClick();
        }
    };
    private final Runnable hideOverlay = new Runnable() {
        @Override public void run() {
            if (overlay != null) overlay.setVisibility(View.GONE);
        }
    };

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
            } else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
                if (player.isPlaying()) {
                    player.setVolume(0.3f);   // a short notification sound: only turn the video down
                    ducked = true;
                }
            } else if (change == AudioManager.AUDIOFOCUS_GAIN) {
                if (ducked) {
                    ducked = false;
                    player.setVolume(muted ? 0f : 1f);
                }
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
            DetailLog.toast(DetailLog.VIDEO, this, "No file to play", Toast.LENGTH_LONG).show();
            Logger.log("PlayerActivity started without a file");
            finish();
            return;
        }
        uri = u;
        // music has its own screen with a notification and background play
        if (!isVideoUri(uri) && isAudioUri(uri)) {
            Intent i = new Intent(this, AudioPlayerActivity.class);
            i.setData(uri);
            i.putExtra(ExternalSave.EXTRA_FROM_EXTERNAL,
                    getIntent().getBooleanExtra(ExternalSave.EXTRA_FROM_EXTERNAL, false));
            i.putExtra(ExternalSave.EXTRA_NAME, getIntent().getStringExtra(ExternalSave.EXTRA_NAME));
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
        external = getIntent().getBooleanExtra(ExternalSave.EXTRA_FROM_EXTERNAL, false);
        if (external) {
            String given = getIntent().getStringExtra(ExternalSave.EXTRA_NAME);
            originUri = uri;
            originName = given != null && given.length() > 0 ? given : shownName;
            keepToken = "play:" + System.identityHashCode(this);
            KeepAliveService.begin(this, keepToken, "Playing " + originName, true, PlayerActivity.class,
                    new Runnable() {
                        @Override public void run() {
                            external = false;   // stopped from the notification: no Save question
                            finish();
                        }
                    });
            KeepAliveService.askNotificationPermission(this);
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        audio = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        setVolumeControlStream(AudioManager.STREAM_MUSIC);   // the volume keys change the video sound
        buildFolderPlaylist();
        if (resumeKey == null) {
            // a file of another app has no path: remember the place by its name and size
            long sz = ExternalSource.sizeOf(getContentResolver(), uri);
            resumeKey = "ext|" + shownName + "|" + sz;
        }
        setRequestedOrientation(ROTATION_VALUES[Math.max(0, Math.min(2, PlayerPrefs.orientation(this)))]);
        buildScreen();
        applySubtitleStyle();
        setupSession();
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

        PlayerControls controls = new PlayerControls(this, "video");
        playBtn = controls.play;
        Button rew = rewBtn = controls.rew;
        Button fwd = fwdBtn = controls.fwd;
        PlayerControls.setStep(rew, fwd, PlayerPrefs.seekStepSec(this));
        root.addView(controls.row, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        controls.prev.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (playlist.size() < 2) say("There is no other video in this folder");
                else playNeighbour(-1);
            }
        }));
        controls.next.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (playlist.size() < 2) say("There is no other video in this folder");
                else playNeighbour(1);
            }
        }));

        seekBar = new SeekBar(this);
        seekBar.setMax(SEEK_MAX);
        seekBar.setContentDescription("Seek bar");
        seekBar.setAccessibilityDelegate(seekDelegate);
        seekBar.setOnSeekBarChangeListener(Tap.w(seekListener));
        root.addView(seekBar, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        frameRow = new LinearLayout(this);
        frameRow.setOrientation(LinearLayout.HORIZONTAL);
        Button prevPic = makeButton("Previous picture");
        prevPic.setContentDescription("Previous picture, one frame back");
        Button nextPic = makeButton("Next picture");
        nextPic.setContentDescription("Next picture, one frame forward");
        frameRow.addView(prevPic, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        frameRow.addView(nextPic, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        frameRow.setVisibility(View.GONE);   // shown when the file has a picture
        root.addView(frameRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        prevPic.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) { stepPicture(-1); }
        }));
        nextPic.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) { stepPicture(1); }
        }));

        chapterRow = new LinearLayout(this);
        chapterRow.setOrientation(LinearLayout.HORIZONTAL);
        Button prevCh = makeButton("Previous chapter");
        Button nextCh = makeButton("Next chapter");
        chapterRow.addView(prevCh, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        chapterRow.addView(nextCh, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        chapterRow.setVisibility(View.GONE);   // shown when the file has chapters
        root.addView(chapterRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        prevCh.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) { jumpChapter(-1); }
        }));
        nextCh.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) { jumpChapter(1); }
        }));

        Button more = makeButton("More");
        root.addView(more, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        info = new TextView(this);
        info.setTextSize(16);
        info.setPadding(pad, pad, pad, pad);
        info.setVisibility(View.GONE);
        root.addView(info, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        videoLayout = new FmVideoLayout(this);
        videoLayout.setMode(PlayerPrefs.pictureMode(this));
        videoLayout.getSubtitleView().setAccessibilityLiveRegion(
                PlayerPrefs.subtitlesAloud(this) ? View.ACCESSIBILITY_LIVE_REGION_POLITE : View.ACCESSIBILITY_LIVE_REGION_NONE);
        videoFrame = new FrameLayout(this);
        videoFrame.addView(videoLayout, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        overlay = new TextView(this);
        overlay.setTextSize(24);
        overlay.setTextColor(0xFFFFFFFF);
        overlay.setBackgroundColor(0xAA000000);
        overlay.setPadding(pad * 2, pad, pad * 2, pad);
        overlay.setGravity(Gravity.CENTER);
        overlay.setVisibility(View.GONE);
        overlay.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        FrameLayout.LayoutParams olp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        videoFrame.addView(overlay, olp);
        videoFrame.setContentDescription(null);
        videoFrame.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        videoFrame.setClickable(true);
        videoFrame.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) { onPictureTap(); }
        }));
        videoFrame.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent e) { return handleTouch(v, e); }
        });
        root.addView(videoFrame, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        rootView = root;
        setContentView(root);

        playBtn.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) { togglePlay(); }
        }));
        rew.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) { seekBy(-stepMs()); }
        }));
        fwd.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) { seekBy(stepMs()); }
        }));
        more.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) { showMore(); }
        }));
    }

    /** Spoken announcement for screen readers; it does not need any visible text. */
    private void announce(String text) {
        DetailLog.add(DetailLog.VIDEO, text);
        try {
            getWindow().getDecorView().announceForAccessibility(text);
        } catch (Throwable ignored) {
        }
    }

    /** The line under the buttons shows only extra state (chapter, repeat A-B, sleep timer, seek preview); empty = hidden. */
    private void setInfo(String text) {
        if (info == null) return;
        if (text == null || text.length() == 0) {
            info.setText("");
            info.setVisibility(View.GONE);
        } else {
            info.setText(text);
            info.setVisibility(View.VISIBLE);
        }
    }

    private void say(String text) {
        try {
            announce(text);
        } catch (Throwable ignored) {
        }
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show();   // announce() has recorded it
    }

    // ------------------------------------------------------------------ engine

    private void startEngine() {
        try {
            player = new FmPlayer(this);
            player.setPreferHardware(PlayerPrefs.hardwareDecoding(this));
            player.setSubtitleEncoding(PlayerPrefs.subEncoding(this));
            player.setBoost(PlayerPrefs.boostPercent(this) / 100f);
            player.setListener(new FmPlayer.Listener() {
                @Override public void onPrepared(long lengthMs) {
                    length = lengthMs;
                    if (startMs > 0 && length > 0 && startMs > length - 10000) player.seekTo(0);
                    else if (startMs > 0) say("Continuing from " + fmtTime(startMs) + ". Use More, Start from the beginning, to restart");
                    if (speed != 1f) player.setSpeed(speed);
                    updateSeekIncrements();
                    updateSession();
                    applyChrome();   // shows the picture-by-picture buttons for a video
                }

                @Override public void onPlayingChanged(boolean playing) {
                    PlayerControls.setPlaying(playBtn, playing);
                    updateSession();
                }

                @Override public void onEnded() {
                    PlayerControls.setPlaying(playBtn, false);
                    PlayerPrefs.setResume(PlayerActivity.this, resumeKey == null ? "" : resumeKey, 0);
                    if (sleepAtEnd) {
                        sleepAtEnd = false;
                        say("Sleep timer: playback stopped at the end of the video");
                        updateSession();
                        return;
                    }
                    if (looping) {
                        player.seekTo(0);
                        player.play();
                    } else if (playlist.size() > 1 && playlistIndex < playlist.size() - 1) {
                        playNeighbour(1);
                    }
                }

                @Override public void onError(String message) {
                    Logger.log("Player error for " + uri + ": " + message);
                    DetailLog.failed(DetailLog.VIDEO, "Video playback", 0, message);
                    if (!triedSoftware && PlayerPrefs.hardwareDecoding(PlayerActivity.this) && player != null) {
                        // the phone's hardware decoder failed: try again with software decoding at the same place
                        triedSoftware = true;
                        say("Hardware decoding failed. Trying software decoding.");
                        player.setPreferHardware(false);
                        if (length == 0) {
                            player.open(uri, startMs);
                            player.play();
                        }
                        return;
                    }
                    DetailLog.toast(DetailLog.VIDEO, PlayerActivity.this, "Cannot play this file: " + message, Toast.LENGTH_LONG).show();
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
                    haveChapters = player != null && !player.getChapters().isEmpty();
                    lastChapter = -1;
                    applyChrome();
                    if (haveChapters) say(player.getChapters().size() + " chapters found in this file");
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
            DetailLog.toast(DetailLog.VIDEO, this, "Player could not start", Toast.LENGTH_LONG).show();
        }
    }

    private void loadMedia(boolean play) {
        DetailLog.add(DetailLog.VIDEO, "Open: " + shownName);
        if (player == null) return;
        startMs = 0;
        if (resumeKey != null) {
            long pos = PlayerPrefs.getResume(this, resumeKey);
            if (pos > 5000) startMs = pos;
        }
        length = 0;
        lastSubtitleTrack = -1;
        triedSoftware = false;
        haveChapters = false;
        lastChapter = -1;
        applyChrome();
        player.setPreferHardware(PlayerPrefs.hardwareDecoding(this));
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
        DetailLog.add(DetailLog.VIDEO, "Play / Pause pressed");
        DetailLog.add(DetailLog.VIDEO, player != null && player.isPlaying() ? "Pause button" : "Play button");
        if (player == null) return;
        if (player.isPlaying()) {
            player.pause();
        } else {
            requestFocus();
            player.play();
        }
    }

    private void seekBy(long delta) {
        DetailLog.add(DetailLog.VIDEO, "Skip " + delta / 1000 + " seconds");
        if (player == null) return;
        long t = player.getTimeMs() + delta;
        if (t < 0) t = 0;
        if (length > 0 && t > length) t = length;
        player.seekTo(t);
        updateSeekDescription(t);
        updateSession();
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
        if (!seekDragging) setInfo(infoText(now));
        if (!seekDragging && length > 0) {
            seekBar.setProgress((int) Math.min(SEEK_MAX, now * SEEK_MAX / length));
            if (Math.abs(now - lastSeekDescAt) >= 5000) updateSeekDescription(now);
        }
        if (haveChapters) {
            int ch = chapterIndexAt(now);
            if (ch != lastChapter) {
                boolean first = lastChapter == -1;
                lastChapter = ch;
                if (ch >= 0 && !first) {
                    announce("Chapter " + (ch + 1) + ": " + player.getChapters().get(ch).title);
                }
            }
        }
        long wall = System.currentTimeMillis();
        if (wall - lastSessionAt > 10000) updateSession();
    }

    private String infoText(long now) {
        StringBuilder sb = new StringBuilder();
        if (haveChapters && player != null) {
            int ch = chapterIndexAt(now);
            if (ch >= 0) {
                sb.append("Chapter ").append(ch + 1).append(" of ").append(player.getChapters().size())
                        .append(", ").append(player.getChapters().get(ch).title);
            }
        }
        if (abA >= 0) {
            if (sb.length() > 0) sb.append(". ");
            sb.append("Repeat A ").append(fmtTime(abA));
            if (abB > abA) sb.append(" to B ").append(fmtTime(abB));
        }
        if (sleepAt > 0) {
            long left = Math.max(0, (sleepAt - System.currentTimeMillis()) / 60000);
            if (sb.length() > 0) sb.append(". ");
            sb.append("Sleep in ").append(left + 1).append(" min");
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
        DetailLog.add(DetailLog.VIDEO, delta > 0 ? "Next pressed" : "Previous pressed");
        DetailLog.add(DetailLog.VIDEO, delta < 0 ? "Previous video" : "Next video");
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
        updateSession();
        say("Playing " + shownName);
    }

    // ------------------------------------------------------------------ More

    private void showMore() {
        DetailLog.add(DetailLog.VIDEO, "More options opened");
        if (player == null) return;
        final List<String> labels = new ArrayList<String>();
        final List<Integer> ids = new ArrayList<Integer>();
        if (player.hasVideo()) { labels.add("Edit this video in Media Studio"); ids.add(34); }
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
        labels.add("Sound boost, now " + PlayerPrefs.boostPercent(this) + " percent. Makes quiet videos louder"); ids.add(22);
        labels.add("Seek step, now " + PlayerPrefs.seekStepSec(this) + " seconds"); ids.add(23);
        labels.add("Screen rotation, now " + ROTATION_NAMES[Math.max(0, Math.min(2, PlayerPrefs.orientation(this)))]); ids.add(24);
        if (player.hasVideo()) {
            labels.add(fullscreen ? "Full screen is on. Turn it off" : "Full screen. Hides the buttons, tap the picture to show them");
            ids.add(25);
        }
        labels.add("Subtitle size, now " + SUB_SIZE_NAMES[PlayerPrefs.subSize(this)]); ids.add(26);
        labels.add("Subtitle colour, now " + SUB_COLOR_NAMES[PlayerPrefs.subColor(this)]); ids.add(27);
        labels.add("Subtitle background, now " + SUB_BG_NAMES[PlayerPrefs.subBackground(this)]); ids.add(28);
        if (player.hasVideo()) {
            labels.add(PlayerPrefs.gestures(this)
                    ? "Touch gestures on the picture are on. Turn them off"
                    : "Touch gestures on the picture are off. Turn them on");
            ids.add(29);
        }
        labels.add("Share this video"); ids.add(30);
        if (haveChapters && player != null) {
            labels.add("Chapters, " + player.getChapters().size() + " in this file"); ids.add(31);
        }
        if (player.hasVideo()) {
            labels.add("Previous picture, one frame back"); ids.add(32);
            labels.add("Next picture, one frame forward"); ids.add(33);
        }
        labels.add("Open with another app"); ids.add(35);
        labels.add("Lock the screen against accidental touches"); ids.add(36);
        labels.add("Video information"); ids.add(15);
        new AlertDialog.Builder(this)
                .setTitle("More")
                .setItems(labels.toArray(new String[0]), Tap.w(new DialogInterface.OnClickListener() {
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
                            case 22: chooseBoost(); break;
                            case 23: chooseStep(); break;
                            case 24: chooseRotation(); break;
                            case 25: setFullscreen(!fullscreen); break;
                            case 26: chooseSubSize(); break;
                            case 27: chooseSubColor(); break;
                            case 28: chooseSubBackground(); break;
                            case 29: toggleGestures(); break;
                            case 30: shareVideo(); break;
                            case 31: showChapters(); break;
                            case 32: stepPicture(-1); break;
                            case 33: stepPicture(1); break;
                            case 34: editVideo(); break;
                            case 35: openWithOther(); break;
                            case 36: lockScreen(); break;
                            default: break;
                        }
                    }
                }))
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
                .setSingleChoiceItems(labels, checked, Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        speed = SPEEDS[which];
                        if (player != null) player.setSpeed(speed);
                        d.dismiss();
                        say("Speed " + fmtSpeed(speed) + "x");
                    }
                }))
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
                .setSingleChoiceItems(labels, checked, Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (player == null) return;
                        player.setAudioTrack(tracks.get(which).id);
                        d.dismiss();
                        say("Selected: " + labels[which]);
                    }
                }))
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
                .setSingleChoiceItems(labels, checked, Tap.w(new DialogInterface.OnClickListener() {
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
                }))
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
                .setItems(labels, Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (player == null) return;
                        long now = audioDelay ? player.getAudioDelayMs() : player.getSubtitleDelayMs();
                        long next = which == 4 ? 0 : now + steps[which];
                        if (audioDelay) player.setAudioDelayMs(next);
                        else player.setSubtitleDelayMs(next);
                        say((audioDelay ? "Audio delay " : "Subtitle delay ") + next + " ms");
                    }
                }))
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
                updateSeekDescription(ms);
                updateSession();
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
        updateSeekDescription(0);
        updateSession();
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
                .setSingleChoiceItems(labels, player.getEqPreset() + 1, Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (player != null) player.setEqPreset(which - 1);
                        d.dismiss();
                        say("Equalizer: " + labels[which]);
                    }
                }))
                .setNegativeButton("Close", null)
                .show();
    }

    // ------------------------------------------------------------------ screenshot

    private void takeScreenshot() {
        DetailLog.add(DetailLog.VIDEO, "Screenshot requested");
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
                .setSingleChoiceItems(ENC_LABELS, checked, Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        PlayerPrefs.setSubEncoding(PlayerActivity.this, ENC_VALUES[which]);
                        if (player != null) player.setSubtitleEncoding(ENC_VALUES[which]);
                        d.dismiss();
                        say("Subtitle encoding: " + ENC_LABELS[which]);
                    }
                }))
                .setNegativeButton("Close", null)
                .show();
    }

    private void showAspect() {
        final String[] labels = {"Best fit", "Fit the screen", "Fill the screen (may crop)", "16 to 9", "4 to 3", "Original size"};
        new AlertDialog.Builder(this)
                .setTitle("Picture size")
                .setSingleChoiceItems(labels, videoLayout.getMode(), Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        videoLayout.setMode(which);
                        PlayerPrefs.setPictureMode(PlayerActivity.this, which);
                        d.dismiss();
                        say(labels[which]);
                    }
                }))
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
                .setItems(labels, Tap.w(new DialogInterface.OnClickListener() {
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
                }))
                .setNegativeButton("Close", null)
                .show();
    }

    private void showSleep() {
        final String[] labels = {"15 minutes", "30 minutes", "45 minutes", "60 minutes", "90 minutes",
                "When this video ends", "Turn off"};
        final int[] mins = {15, 30, 45, 60, 90, -1, 0};
        new AlertDialog.Builder(this)
                .setTitle("Sleep timer")
                .setItems(labels, Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (mins[which] == 0) {
                            sleepAt = 0;
                            sleepAtEnd = false;
                            say("Sleep timer is off");
                        } else if (mins[which] < 0) {
                            sleepAt = 0;
                            sleepAtEnd = true;
                            say("Playback will stop when this video ends");
                        } else {
                            sleepAtEnd = false;
                            sleepAt = System.currentTimeMillis() + mins[which] * 60000L;
                            say("Playback will pause in " + labels[which]);
                        }
                    }
                }))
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

    // ------------------------------------------------------------------ seek bar, seek step

    private long stepMs() {
        return PlayerPrefs.seekStepSec(this) * 1000L;
    }

    /** Screen reader: swipe up / down on the seek bar moves by the seek step (not by 5 percent). */
    private final View.AccessibilityDelegate seekDelegate = new View.AccessibilityDelegate() {
        @Override
        public boolean performAccessibilityAction(View host, int action, Bundle args) {
            if (player != null && (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                    || action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) {
                long delta = action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD ? stepMs() : -stepMs();
                seekBy(delta);
                long now = player.getTimeMs();
                host.announceForAccessibility(fmtTime(now) + (length > 0 ? " of " + fmtTime(length) : ""));
                return true;
            }
            return super.performAccessibilityAction(host, action, args);
        }
    };

    private final SeekBar.OnSeekBarChangeListener seekListener = new SeekBar.OnSeekBarChangeListener() {
        @Override public void onProgressChanged(SeekBar b, int progress, boolean fromUser) {
            if (!fromUser || player == null || length <= 0) return;
            long ms = (long) progress * length / SEEK_MAX;
            if (seekDragging) {
                setInfo("Seek to " + fmtTime(ms) + " of " + fmtTime(length));
            } else {
                // moved by keyboard or by a screen reader
                player.seekTo(ms);
                updateSeekDescription(ms);
                updateSession();
            }
        }

        @Override public void onStartTrackingTouch(SeekBar b) {
            seekDragging = true;
        }

        @Override public void onStopTrackingTouch(SeekBar b) {
            seekDragging = false;
            if (player != null && length > 0) {
                long ms = (long) b.getProgress() * length / SEEK_MAX;
                DetailLog.add(DetailLog.VIDEO, "Seek bar moved to " + fmtTime(ms));
                player.seekTo(ms);
                updateSeekDescription(ms);
                updateSession();
            }
        }
    };

    private void updateSeekDescription(long now) {
        if (seekBar == null) return;
        lastSeekDescAt = now;
        String d = fmtTime(now) + " of " + (length > 0 ? fmtTime(length) : "unknown");
        if (Build.VERSION.SDK_INT >= 30) {
            seekBar.setStateDescription(d);
        } else {
            seekBar.setContentDescription("Seek bar, " + d);
        }
    }

    private void updateSeekIncrements() {
        if (seekBar == null || length <= 0) return;
        seekBar.setKeyProgressIncrement((int) Math.max(1, stepMs() * SEEK_MAX / length));
        updateSeekDescription(player == null ? 0 : player.getTimeMs());
    }

    // ------------------------------------------------------------------ touch gestures on the picture

    private void showOverlay(String text) {
        if (overlay == null) return;
        overlay.setText(text);
        overlay.setVisibility(View.VISIBLE);
        handler.removeCallbacks(hideOverlay);
        handler.postDelayed(hideOverlay, 900);
    }

    private float currentBrightness() {
        float b = getWindow().getAttributes().screenBrightness;
        if (b < 0) {
            try {
                b = Settings.System.getInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS) / 255f;
            } catch (Throwable t) {
                b = 0.5f;
            }
        }
        return Math.max(0.02f, Math.min(1f, b));
    }

    /** What a single tap on the picture does: play / pause, or in full screen show / hide the buttons. */
    private void onPictureTap() {
        if (fullscreen) {
            controlsShown = !controlsShown;
            applyChrome();
        } else {
            togglePlay();
        }
    }

    private boolean handleTouch(View v, MotionEvent e) {
        if (!PlayerPrefs.gestures(this) || player == null) return false;   // normal tap handling
        int w = Math.max(1, v.getWidth()), h = Math.max(1, v.getHeight());
        float slop = ViewConfiguration.get(this).getScaledTouchSlop();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                gDownX = e.getX();
                gDownY = e.getY();
                gMode = G_NONE;
                gMoved = false;
                gStartPos = player.getTimeMs();
                gPreviewPos = gStartPos;
                gStartVol = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
                gStartBright = currentBrightness();
                handler.postDelayed(longPress, 500);
                return true;
            case MotionEvent.ACTION_MOVE: {
                if (gMode == G_FAST) return true;
                float dx = e.getX() - gDownX, dy = e.getY() - gDownY;
                if (gMode == G_NONE) {
                    if (Math.abs(dx) < slop && Math.abs(dy) < slop) return true;
                    gMoved = true;
                    handler.removeCallbacks(longPress);
                    handler.removeCallbacks(singleTap);
                    lastTapTime = 0;
                    if (Math.abs(dy) > Math.abs(dx)) gMode = gDownX < w / 2f ? G_BRIGHT : G_VOLUME;
                    else gMode = G_SEEK;
                }
                if (gMode == G_VOLUME) {
                    int max = Math.max(1, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                    int vol = Math.max(0, Math.min(max, Math.round(gStartVol - dy / (h * 0.7f) * max)));
                    try {
                        audio.setStreamVolume(AudioManager.STREAM_MUSIC, vol, 0);
                    } catch (Throwable ignored) {
                    }
                    showOverlay("Volume " + (vol * 100 / max) + " percent");
                } else if (gMode == G_BRIGHT) {
                    float b = Math.max(0.02f, Math.min(1f, gStartBright - dy / (h * 0.7f)));
                    WindowManager.LayoutParams lp = getWindow().getAttributes();
                    lp.screenBrightness = b;
                    getWindow().setAttributes(lp);
                    showOverlay("Brightness " + Math.round(b * 100) + " percent");
                } else if (gMode == G_SEEK) {
                    long delta = (long) (dx / w * 90000f);   // a swipe over the whole width is 90 seconds
                    long t = gStartPos + delta;
                    if (t < 0) t = 0;
                    if (length > 0 && t > length) t = length;
                    gPreviewPos = t;
                    long shown = t - gStartPos;
                    showOverlay("Go to " + fmtTime(t) + " (" + (shown >= 0 ? "+" : "-") + fmtTime(Math.abs(shown)) + ")");
                }
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
            case MotionEvent.ACTION_UP: {
                handler.removeCallbacks(longPress);
                boolean up = e.getActionMasked() == MotionEvent.ACTION_UP;
                if (gMode == G_SEEK && up) {
                    player.seekTo(gPreviewPos);
                    updateSeekDescription(gPreviewPos);
                    updateSession();
                } else if (gMode == G_FAST) {
                    player.setSpeed(gSavedSpeed);
                    showOverlay("Speed " + fmtSpeed(gSavedSpeed) + "x");
                } else if (gMode == G_NONE && up && !gMoved) {
                    long now = e.getEventTime();
                    float x = e.getX();
                    if (now - lastTapTime < 300) {
                        handler.removeCallbacks(singleTap);
                        lastTapTime = 0;
                        if (x < w / 3f) {
                            seekBy(-stepMs());
                            showOverlay("Back " + PlayerPrefs.seekStepSec(this) + " seconds");
                        } else if (x > w * 2f / 3f) {
                            seekBy(stepMs());
                            showOverlay("Forward " + PlayerPrefs.seekStepSec(this) + " seconds");
                        } else {
                            boolean was = player.isPlaying();
                            togglePlay();
                            showOverlay(was ? "Paused" : "Playing");
                        }
                    } else {
                        lastTapTime = now;
                        handler.postDelayed(singleTap, 300);
                    }
                }
                gMode = G_NONE;
                return true;
            }
            default:
                return true;
        }
    }

    // ------------------------------------------------------------------ full screen, rotation

    /** Shows or hides the buttons: hidden in Picture in Picture and (until a tap) in full screen. */
    private void applyChrome() {
        if (rootView == null) return;
        boolean hide = inPip || (fullscreen && !controlsShown);
        for (int i = 0; i < rootView.getChildCount(); i++) {
            View c = rootView.getChildAt(i);
            if (c == videoFrame) continue;
            boolean show = !hide;
            if (c == frameRow) show = show && player != null && player.hasVideo();
            if (c == chapterRow) show = show && haveChapters;
            c.setVisibility(show ? View.VISIBLE : View.GONE);
        }
        android.app.ActionBar bar = getActionBar();
        if (bar != null) {
            if (fullscreen || inPip || lockCover != null) bar.hide();
            else bar.show();
        }
        int flags = 0;
        if (fullscreen) {
            flags = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN;
        }
        getWindow().getDecorView().setSystemUiVisibility(flags);
        if (videoFrame != null) {
            if (!fullscreen) {
                videoFrame.setContentDescription(null);
                videoFrame.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            } else {
                videoFrame.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
                videoFrame.setContentDescription(controlsShown ? "Video. Double tap to hide the buttons" : "Video. Double tap to show the buttons");
            }
        }
    }

    private void setFullscreen(boolean on) {
        fullscreen = on;
        controlsShown = false;
        applyChrome();
        say(on ? "Full screen. Tap the picture to show the buttons. Back leaves full screen." : "Full screen is off");
    }

    private void chooseRotation() {
        choose("Screen rotation", ROTATION_NAMES, PlayerPrefs.orientation(this), new Pick() {
            @Override public void picked(int which) {
                PlayerPrefs.setOrientation(PlayerActivity.this, which);
                setRequestedOrientation(ROTATION_VALUES[which]);
                say("Screen rotation: " + ROTATION_NAMES[which]);
            }
        });
    }

    // ------------------------------------------------------------------ small choosers

    private interface Pick {
        void picked(int which);
    }

    private void choose(String title, String[] names, int checked, final Pick pick) {
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setSingleChoiceItems(names, checked, Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        d.dismiss();
                        pick.picked(which);
                    }
                }))
                .setNegativeButton("Close", null)
                .show();
    }

    private void chooseBoost() {
        final String[] names = new String[BOOSTS.length];
        int checked = 0;
        for (int i = 0; i < BOOSTS.length; i++) {
            names[i] = BOOSTS[i] + " percent" + (BOOSTS[i] == 100 ? " (normal)" : "");
            if (BOOSTS[i] == PlayerPrefs.boostPercent(this)) checked = i;
        }
        choose("Sound boost", names, checked, new Pick() {
            @Override public void picked(int which) {
                PlayerPrefs.setBoostPercent(PlayerActivity.this, BOOSTS[which]);
                if (player != null) player.setBoost(BOOSTS[which] / 100f);
                say(BOOSTS[which] == 100 ? "Sound boost is off"
                        : "Sound boost " + BOOSTS[which] + " percent. Very loud parts can sound rough at a high boost.");
            }
        });
    }

    private void chooseStep() {
        final String[] names = new String[STEPS.length];
        int checked = 1;
        for (int i = 0; i < STEPS.length; i++) {
            names[i] = STEPS[i] + " seconds";
            if (STEPS[i] == PlayerPrefs.seekStepSec(this)) checked = i;
        }
        choose("Seek step", names, checked, new Pick() {
            @Override public void picked(int which) {
                PlayerPrefs.setSeekStepSec(PlayerActivity.this, STEPS[which]);
                if (rewBtn != null && fwdBtn != null) {
                    PlayerControls.setStep(rewBtn, fwdBtn, PlayerPrefs.seekStepSec(PlayerActivity.this));
                }
                updateSeekIncrements();
                say("Seek step " + STEPS[which] + " seconds");
            }
        });
    }

    private void chooseSubSize() {
        choose("Subtitle size", SUB_SIZE_NAMES, PlayerPrefs.subSize(this), new Pick() {
            @Override public void picked(int which) {
                PlayerPrefs.setSubSize(PlayerActivity.this, which);
                applySubtitleStyle();
                say("Subtitle size: " + SUB_SIZE_NAMES[which]);
            }
        });
    }

    private void chooseSubColor() {
        choose("Subtitle colour", SUB_COLOR_NAMES, PlayerPrefs.subColor(this), new Pick() {
            @Override public void picked(int which) {
                PlayerPrefs.setSubColor(PlayerActivity.this, which);
                applySubtitleStyle();
                say("Subtitle colour: " + SUB_COLOR_NAMES[which]);
            }
        });
    }

    private void chooseSubBackground() {
        choose("Subtitle background", SUB_BG_NAMES, PlayerPrefs.subBackground(this), new Pick() {
            @Override public void picked(int which) {
                PlayerPrefs.setSubBackground(PlayerActivity.this, which);
                applySubtitleStyle();
                say("Subtitle background: " + SUB_BG_NAMES[which]);
            }
        });
    }

    private void applySubtitleStyle() {
        TextView t = videoLayout.getSubtitleView();
        t.setTextSize(SUB_SP[Math.max(0, Math.min(3, PlayerPrefs.subSize(this)))]);
        t.setTextColor(SUB_COLORS[Math.max(0, Math.min(3, PlayerPrefs.subColor(this)))]);
        t.setBackgroundColor(SUB_BG[Math.max(0, Math.min(2, PlayerPrefs.subBackground(this)))]);
        videoLayout.requestLayout();
    }

    private void toggleGestures() {
        boolean now = !PlayerPrefs.gestures(this);
        PlayerPrefs.setGestures(this, now);
        say(now ? "Touch gestures are on: double tap sides to seek, swipe for volume and brightness, hold for double speed"
                : "Touch gestures are off");
    }

    private void shareVideo() {
        DetailLog.add(DetailLog.VIDEO, "Share video");
        try {
            Uri u = uri;
            if ("file".equals(u.getScheme()) && u.getPath() != null) {
                u = FmFileProvider.getUriForFile(this, new File(u.getPath()));
            }
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType("video/*");
            i.putExtra(Intent.EXTRA_STREAM, u);
            i.setClipData(android.content.ClipData.newRawUri("", u));
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(i, "Share video"));
        } catch (Throwable t) {
            Logger.log("Share video error", t);
            say("This video could not be shared");
        }
    }

    // ------------------------------------------------------------------ editor, other apps, touch lock

    private void editVideo() {
        DetailLog.add(DetailLog.VIDEO, "Edit video");
        try {
            if (player != null) player.pause();
            Intent i = new Intent(this, StudioEditorActivity.class);
            if ("file".equals(uri.getScheme()) && uri.getPath() != null) {
                i.putExtra("path", uri.getPath());
            } else {
                i.setData(uri);
            }
            startActivity(i);
        } catch (Throwable t) {
            Logger.log("Open editor error", t);
            say("The editor could not be opened");
        }
    }

    private void openWithOther() {
        try {
            if (player != null) player.pause();
            Uri u = uri;
            if ("file".equals(u.getScheme()) && u.getPath() != null) {
                u = FmFileProvider.getUriForFile(this, new File(u.getPath()));
            }
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(u, player != null && player.hasVideo() ? "video/*" : "audio/*");
            i.setClipData(android.content.ClipData.newRawUri("", u));
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            Intent chooser = Intent.createChooser(i, "Open with");
            chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            chooser.putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, new ComponentName[]{
                    new ComponentName(this, PlayerActivity.class),
                    new ComponentName(this, ExternalOpenActivity.class)});
            startActivity(chooser);
        } catch (Throwable t) {
            Logger.log("Open with other app error", t);
            say("No other app could open this file");
        }
    }

    private View lockCover;

    /** A cover over the whole screen takes every touch until the Unlock button is held. */
    private void lockScreen() {
        DetailLog.add(DetailLog.VIDEO, "Screen locked");
        if (lockCover != null || rootView == null) return;
        FrameLayout cover = new FrameLayout(this);
        cover.setClickable(true);
        final Button unlock = makeButton("Unlock: press and hold");
        unlock.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) { say("Press and hold to unlock"); }
        }));
        unlock.setOnLongClickListener(Tap.w(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                unlockScreen();
                return true;
            }
        }));
        cover.addView(unlock, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
        lockCover = cover;
        addContentView(cover, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        rootView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        if (getActionBar() != null) getActionBar().hide();
        say("Screen locked");
        unlock.postDelayed(new Runnable() {
            @Override public void run() {
                // bring the screen reader to the only button that is left
                unlock.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED);
            }
        }, 300);
    }

    private void unlockScreen() {
        DetailLog.add(DetailLog.VIDEO, "Screen unlocked");
        if (lockCover == null) return;
        ((ViewGroup) lockCover.getParent()).removeView(lockCover);
        lockCover = null;
        rootView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        if (getActionBar() != null && !fullscreen) getActionBar().show();
        say("Screen unlocked");
    }

    // ------------------------------------------------------------------ picture by picture, chapters

    private void stepPicture(int dir) {
        if (player == null) return;
        if (!player.hasVideo()) {
            say("This file has no picture");
            return;
        }
        player.stepFrame(dir);   // the engine announces the picture number and its exact time
    }

    /** Index of the chapter that contains this time, or -1 before the first chapter. */
    private int chapterIndexAt(long ms) {
        if (player == null) return -1;
        List<FmChapters.Chapter> l = player.getChapters();
        int idx = -1;
        for (int i = 0; i < l.size(); i++) {
            if (l.get(i).startMs <= ms) idx = i;
            else break;
        }
        return idx;
    }

    private void jumpChapter(int dir) {
        if (player == null) return;
        List<FmChapters.Chapter> l = player.getChapters();
        if (l.isEmpty()) {
            say("This file has no chapters");
            return;
        }
        long now = player.getTimeMs();
        int cur = chapterIndexAt(now);
        int target;
        if (dir > 0) {
            target = cur + 1;
            if (target >= l.size()) {
                say("This is the last chapter");
                return;
            }
        } else {
            // a few seconds into a chapter: Previous goes to its start, otherwise to the chapter before
            target = (cur >= 0 && now - l.get(cur).startMs > 3000) ? cur : cur - 1;
            if (target < 0) {
                player.seekTo(0);
                say("Start of the file");
                updateSession();
                return;
            }
        }
        goToChapter(target);
    }

    private void goToChapter(int index) {
        List<FmChapters.Chapter> l = player.getChapters();
        if (index < 0 || index >= l.size()) return;
        long ms = l.get(index).startMs;
        player.seekTo(ms);
        lastChapter = index;
        updateSeekDescription(ms);
        updateSession();
        say("Chapter " + (index + 1) + " of " + l.size() + ": " + l.get(index).title + ", " + fmtTime(ms));
    }

    private void showChapters() {
        if (player == null) return;
        final List<FmChapters.Chapter> l = player.getChapters();
        if (l.isEmpty()) {
            say("This file has no chapters");
            return;
        }
        final String[] labels = new String[l.size()];
        for (int i = 0; i < labels.length; i++) {
            labels[i] = (i + 1) + ". " + l.get(i).title + ", " + fmtTime(l.get(i).startMs);
        }
        new AlertDialog.Builder(this)
                .setTitle("Chapters")
                .setSingleChoiceItems(labels, Math.max(0, chapterIndexAt(player.getTimeMs())),
                        Tap.w(new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface d, int which) {
                                d.dismiss();
                                if (player != null) goToChapter(which);
                            }
                        }))
                .setNegativeButton("Close", null)
                .show();
    }

    /** Next / previous from a headset or the lock screen: chapters if the file has them, else videos, else a jump. */
    private void skip(int dir) {
        if (haveChapters) jumpChapter(dir);
        else if (playlist.size() > 1 && (dir > 0 || (player != null && player.getTimeMs() < 3000))) playNeighbour(dir);
        else if (dir < 0 && player != null) player.seekTo(0);
        else seekBy(dir * stepMs());
    }

    // ------------------------------------------------------------------ headset buttons, lock screen, keyboard

    private void setupSession() {
        try {
            session = new MediaSession(this, "FileManagerVideo");
            session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
            session.setCallback(new MediaSession.Callback() {
                @Override public void onPlay() {
                    if (player != null) {
                        requestFocus();
                        player.play();
                    }
                }

                @Override public void onPause() {
                    if (player != null) player.pause();
                }

                @Override public void onStop() {
                    if (player != null) player.pause();
                }

                @Override public void onSkipToNext() {
                    skip(1);
                }

                @Override public void onSkipToPrevious() {
                    skip(-1);
                }

                @Override public void onFastForward() {
                    seekBy(stepMs());
                }

                @Override public void onRewind() {
                    seekBy(-stepMs());
                }

                @Override public void onSeekTo(long pos) {
                    if (player != null) player.seekTo(pos);
                    updateSession();
                }
            });
            session.setActive(true);
        } catch (Throwable t) {
            Logger.log("Video media session error", t);
            session = null;
        }
    }

    /** Tells the phone (lock screen, headset, watch) what is playing and where. */
    private void updateSession() {
        lastSessionAt = System.currentTimeMillis();
        if (session == null) return;
        try {
            session.setMetadata(new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, shownName)
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, length)
                    .build());
            boolean playing = player != null && player.isPlaying();
            long pos = player == null ? 0 : player.getTimeMs();
            session.setPlaybackState(new PlaybackState.Builder()
                    .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                            | PlaybackState.ACTION_STOP | PlaybackState.ACTION_SEEK_TO
                            | PlaybackState.ACTION_FAST_FORWARD | PlaybackState.ACTION_REWIND
                            | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS)
                    .setState(playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED, pos, playing ? speed : 0f)
                    .build());
        } catch (Throwable t) {
            Logger.log("Video session update error", t);
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (player != null && event.getRepeatCount() == 0) {
            switch (keyCode) {
                case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                case KeyEvent.KEYCODE_HEADSETHOOK:
                    togglePlay();
                    return true;
                case KeyEvent.KEYCODE_MEDIA_PLAY:
                    if (!player.isPlaying()) togglePlay();
                    return true;
                case KeyEvent.KEYCODE_MEDIA_PAUSE:
                case KeyEvent.KEYCODE_MEDIA_STOP:
                    if (player.isPlaying()) player.pause();
                    return true;
                case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                    seekBy(stepMs());
                    return true;
                case KeyEvent.KEYCODE_MEDIA_REWIND:
                    seekBy(-stepMs());
                    return true;
                case KeyEvent.KEYCODE_MEDIA_NEXT:
                    skip(1);
                    return true;
                case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                    skip(-1);
                    return true;
                case KeyEvent.KEYCODE_PERIOD:   // keyboard: "." next picture, "," previous picture
                    stepPicture(1);
                    return true;
                case KeyEvent.KEYCODE_COMMA:
                    stepPicture(-1);
                    return true;
                default:
                    break;
            }
        }
        return super.onKeyDown(keyCode, event);
    }

    // ------------------------------------------------------------------ picture in picture

    private boolean pipSupported() {
        return Build.VERSION.SDK_INT >= 26
                && getPackageManager().hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE);
    }

    private void enterPip() {
        DetailLog.add(DetailLog.VIDEO, "Picture in Picture");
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
        applyChrome();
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

    /** Back: a file of another app can be saved before the player closes. */
    @Override
    public void onBackPressed() {
        if (lockCover != null) {
            say("The screen is locked. Press and hold Unlock first.");
            return;
        }
        if (fullscreen) {
            setFullscreen(false);
            return;
        }
        if (external && originUri != null) {
            ExternalSave.askOnExit(this, originUri, originName, new Runnable() {
                @Override public void run() {
                    external = false;
                    finish();
                }
            });
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onStop() {
        super.onStop();
        saveResume();
        if (external) {
            // Open with: the screen went off or another app came in front. The sound goes on (the picture
            // is paused by the engine when the screen takes its surface) until Back is pressed or the app is closed.
            return;
        }
        handler.removeCallbacks(ticker);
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
        if (noisyRegistered) {
            try {
                unregisterReceiver(noisy);
            } catch (Throwable ignored) {
            }
            noisyRegistered = false;
        }
        if (keepToken != null) KeepAliveService.end(this, keepToken);
        handler.removeCallbacks(longPress);
        handler.removeCallbacks(singleTap);
        handler.removeCallbacks(hideOverlay);
        if (session != null) {
            try {
                session.setActive(false);
                session.release();
            } catch (Throwable ignored) {
            }
            session = null;
        }
        if (current == this) current = null;
        super.onDestroy();
    }
}
