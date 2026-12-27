package com.wajeeh.filemanager;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.widget.Toast;

import com.wajeeh.fmengine.FmPlayer;
import com.wajeeh.fmengine.FmTrack;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Random;

/**
 * Plays music with our own engine (fmengine) in the background: a notification with buttons, lock screen and headset
 * buttons, playlist of the folder, shuffle, repeat, equalizer, speed, sleep timer, and it remembers where long
 * recordings (podcasts, audio books) stopped.
 */
public class AudioService extends Service {

    static final String ACTION_PLAY_LIST = "com.wajeeh.filemanager.audio.PLAY_LIST";
    static final String ACTION_TOGGLE = "com.wajeeh.filemanager.audio.TOGGLE";
    static final String ACTION_NEXT = "com.wajeeh.filemanager.audio.NEXT";
    static final String ACTION_PREV = "com.wajeeh.filemanager.audio.PREV";
    static final String ACTION_STOP = "com.wajeeh.filemanager.audio.STOP";

    private static final String CHANNEL = "audio_playback";
    private static final int NOTIF_ID = 4711;
    private static final long LONG_AUDIO_MS = 10L * 60 * 1000;   // positions are remembered for recordings longer than this

    /** The running service (the screen in the same app talks to it directly). */
    static AudioService instance;

    private FmPlayer mp;
    private MediaSession session;
    private AudioManager audio;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Random random = new Random();

    private final List<String> list = new ArrayList<String>();
    private final ArrayList<Integer> history = new ArrayList<Integer>();
    private int index = -1;
    private boolean shuffle = false;
    private int repeat = 0;            // 0 off, 1 all, 2 one
    private float speed = 1f;
    private int eqPreset = -1;
    private final java.util.HashSet<Integer> played = new java.util.HashSet<Integer>();   // shuffle: already heard
    private long length = 0;
    private long lastTime = 0;
    private long pendingSeek = -1;
    private boolean ended = false;
    private boolean stopped = false;   // after Stop the notification must not come back
    private boolean pausedByFocus = false;
    private boolean ducked = false;
    private long sleepAt = 0;
    private long abA = -1, abB = -1;
    private long lastSaved = 0;
    private String resumeKey = null;
    private boolean noisyRegistered = false;
    private PowerManager.WakeLock wake;
    private String metaTitle = null;
    private String metaArtist = null;
    private String extUri = null;    // "Open with": address of the file that another app opened (for Save)
    private String extName = null;

    private final AudioManager.OnAudioFocusChangeListener focusListener = new AudioManager.OnAudioFocusChangeListener() {
        @Override public void onAudioFocusChange(int change) {
            if (mp == null) return;
            if (change == AudioManager.AUDIOFOCUS_LOSS) {
                if (mp.isPlaying()) mp.pause();
                pausedByFocus = false;
            } else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                if (mp.isPlaying()) {
                    mp.pause();
                    pausedByFocus = true;
                }
            } else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
                if (mp.isPlaying()) {
                    mp.setVolume(0.3f);
                    ducked = true;
                }
            } else if (change == AudioManager.AUDIOFOCUS_GAIN) {
                if (ducked) {
                    mp.setVolume(1f);
                    ducked = false;
                }
                if (pausedByFocus) {
                    pausedByFocus = false;
                    mp.play();
                }
            }
        }
    };

    private final BroadcastReceiver noisy = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (mp != null && mp.isPlaying()) mp.pause();   // headphones were unplugged
        }
    };

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            tick();
            handler.postDelayed(this, 500);
        }
    };

    // ------------------------------------------------------------------ start / stop

    /** Starts (or restarts) playing a list. entries are file paths or content:// addresses. */
    static void start(Context c, ArrayList<String> entries, int index, Uri data) {
        start(c, entries, index, data, false, null);
    }

    /** Same; external = true when the file was opened from another app ("Open with"). */
    static void start(Context c, ArrayList<String> entries, int index, Uri data, boolean external, String name) {
        Intent i = new Intent(c, AudioService.class);
        i.setAction(ACTION_PLAY_LIST);
        i.putStringArrayListExtra("list", entries);
        i.putExtra("index", index);
        if (external && data != null) {
            i.putExtra(ExternalSave.EXTRA_FROM_EXTERNAL, true);
            i.putExtra("ext_uri", data.toString());
            i.putExtra(ExternalSave.EXTRA_NAME, name);
        }
        if (data != null) {
            i.setData(data);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        }
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
        else c.startService(i);
    }

    /** Plays this file and the other music files of its folder. */
    static void startFile(Context c, File f) {
        startFile(c, f, false, null);
    }

    /** Same; external = true when the file was opened from another app ("Open with"). */
    static void startFile(Context c, File f, boolean external, String name) {
        Intent i = new Intent(c, AudioService.class);
        i.setAction(ACTION_PLAY_LIST);
        i.putExtra("file", f.getAbsolutePath());
        if (external) {
            i.putExtra(ExternalSave.EXTRA_FROM_EXTERNAL, true);
            i.putExtra("ext_uri", Uri.fromFile(f).toString());
            i.putExtra(ExternalSave.EXTRA_NAME, name != null ? name : f.getName());
        }
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
        else c.startService(i);
    }

    private static int folderList(File f, List<String> out) {
        File dir = f.getParentFile();
        File[] all = dir == null ? null : dir.listFiles();
        List<File> songs = new ArrayList<File>();
        if (all != null) {
            for (File x : all) if (x.isFile() && Util.isAudio(x)) songs.add(x);
        }
        Collections.sort(songs, new Comparator<File>() {
            @Override public int compare(File a, File b) {
                return a.getName().compareToIgnoreCase(b.getName());
            }
        });
        for (File x : songs) out.add(x.getAbsolutePath());
        int i = out.indexOf(f.getAbsolutePath());
        if (i < 0) {
            out.add(f.getAbsolutePath());
            i = out.size() - 1;
        }
        return i;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        audio = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Music playback", NotificationManager.IMPORTANCE_LOW);
            ch.setSound(null, null);
            ((NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE)).createNotificationChannel(ch);
        }
        try {
            mp = new FmPlayer(this);
            android.content.SharedPreferences sp = getSharedPreferences("audio", MODE_PRIVATE);
            shuffle = sp.getBoolean("shuffle", false);
            repeat = sp.getInt("repeat", 0);
            setSpeed(sp.getFloat("speed", 1f));
            setEqPreset(sp.getInt("eq", -1));
            mp.setBoost(PlayerPrefs.boostPercent(this) / 100f);
            mp.setListener(new FmPlayer.Listener() {
                @Override public void onPrepared(long lengthMs) {
                    length = lengthMs;
                    restoreResume();
                    readMeta();
                    refresh();
                }

                @Override public void onPlayingChanged(boolean playing) {
                    wake(playing);
                    if (playing) readMeta();
                    refresh();
                }

                @Override public void onEnded() {
                    onTrackEnded();
                }

                @Override public void onError(String message) {
                    DetailLog.failed(DetailLog.AUDIO, "Audio playback", 0, message);
                    onTrackError();
                }

                @Override public void onMessage(String message) {
                }

                @Override public void onVideoSize(int width, int height) {
                }

                @Override public void onSubtitle(String textOrNull) {
                }

                @Override public void onTracksChanged() {
                }
            });
        } catch (Throwable t) {
            Logger.log("Audio engine init error", t);
            DetailLog.toast(DetailLog.AUDIO, this, "The audio engine could not start", Toast.LENGTH_LONG).show();
            mp = null;
        }
        try {
            session = new MediaSession(this, "FileManagerAudio");
            session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
            session.setCallback(new MediaSession.Callback() {
                @Override public void onPlay() { play(); }
                @Override public void onPause() { pause(); }
                @Override public void onSkipToNext() { next(); }
                @Override public void onSkipToPrevious() { prev(); }
                @Override public void onStop() { stopPlayback(); }
                @Override public void onSeekTo(long pos) { seekTo(pos); }
                @Override public void onFastForward() { seekBy(step()); }
                @Override public void onRewind() { seekBy(-step()); }
            });
            session.setActive(true);
        } catch (Throwable t) {
            Logger.log("Media session error", t);
        }
        registerReceiver(noisy, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
        noisyRegistered = true;
        handler.post(ticker);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String act = intent == null ? null : intent.getAction();
        if (act == null || mp == null) {
            if (list.isEmpty()) {
                goForeground();      // a start request must always show its notification
                stopPlayback();
            }
            return START_NOT_STICKY;
        }
        if (ACTION_PLAY_LIST.equals(act)) {
            int startIndex = intent.getIntExtra("index", 0);
            String file = intent.getStringExtra("file");
            ArrayList<String> l;
            if (file != null) {
                l = new ArrayList<String>();
                startIndex = folderList(new File(file), l);
            } else {
                l = intent.getStringArrayListExtra("list");
            }
            if ((l == null || l.isEmpty()) && intent.getDataString() != null) {
                l = new ArrayList<String>();
                l.add(intent.getDataString());
            }
            if (l == null || l.isEmpty()) {
                goForeground();
                stopPlayback();
                return START_NOT_STICKY;
            }
            stopped = false;
            list.clear();
            list.addAll(l);
            history.clear();
            played.clear();
            handler.removeCallbacks(ticker);
            handler.post(ticker);
            if (intent.getBooleanExtra(ExternalSave.EXTRA_FROM_EXTERNAL, false)) {
                extUri = intent.getStringExtra("ext_uri");
                extName = intent.getStringExtra(ExternalSave.EXTRA_NAME);
            } else {
                extUri = null;
                extName = null;
            }
            goForeground();
            playIndex(Math.max(0, Math.min(startIndex, list.size() - 1)));
        } else if (ACTION_TOGGLE.equals(act)) {
            toggle();
        } else if (ACTION_NEXT.equals(act)) {
            next();
        } else if (ACTION_PREV.equals(act)) {
            prev();
        } else if (ACTION_STOP.equals(act)) {
            stopPlayback();
        }
        return START_NOT_STICKY;
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        wake(false);
        saveResume();
        try {
            audio.abandonAudioFocus(focusListener);
        } catch (Throwable ignored) {
        }
        if (noisyRegistered) {
            try {
                unregisterReceiver(noisy);
            } catch (Throwable ignored) {
            }
        }
        if (session != null) {
            try {
                session.setActive(false);
                session.release();
            } catch (Throwable ignored) {
            }
        }
        if (mp != null) {
            try {
                mp.release();
            } catch (Throwable t) {
                Logger.log("Audio release error", t);
            }
            mp = null;
        }
        if (instance == this) instance = null;
        super.onDestroy();
    }

    /** True while the song that plays belongs to another app ("Open with", a content:// address). */
    boolean playingFromOtherApp() {
        return index >= 0 && index < list.size() && list.get(index).startsWith("content://");
    }

    /** Address of the file that another app opened here ("Open with"), or null for the person's own music. */
    Uri externalOrigin() {
        return extUri == null ? null : Uri.parse(extUri);
    }

    String externalName() {
        return extName;
    }

    /** The app was closed from the recent apps list: music of another app's file ends with it. */
    @Override
    public void onTaskRemoved(Intent rootIntent) {
        if (playingFromOtherApp() || extUri != null) stopPlayback();
        super.onTaskRemoved(rootIntent);
    }

    /** Stops the music and removes the notification. */
    void stopPlayback() {
        DetailLog.add(DetailLog.AUDIO, "Playback stopped");
        stopped = true;
        wake(false);
        saveResume();
        handler.removeCallbacks(ticker);
        if (mp != null) {
            try {
                mp.pause();
            } catch (Throwable ignored) {
            }
        }
        try {
            audio.abandonAudioFocus(focusListener);
        } catch (Throwable ignored) {
        }
        stopForeground(true);
        stopSelf();
    }

    // ------------------------------------------------------------------ playing

    private void playIndex(int i) {
        if (i >= 0 && i < list.size()) DetailLog.add(DetailLog.AUDIO, "Track " + (i + 1) + " of " + list.size() + ": " + titleAt(i));
        if (mp == null || i < 0 || i >= list.size()) return;
        saveResume();
        index = i;
        played.add(i);
        ended = false;
        length = 0;
        lastTime = 0;
        abA = -1;
        abB = -1;
        pendingSeek = -1;
        metaTitle = null;
        metaArtist = null;
        String s = list.get(i);
        resumeKey = null;
        try {
            Uri u;
            if (s.startsWith("content://")) {
                u = Uri.parse(s);
            } else {
                File f = new File(s);
                resumeKey = f.getAbsolutePath() + "|" + f.length();
                u = Uri.fromFile(f);
            }
            requestFocus();
            mp.open(u, 0);
            mp.play();
        } catch (Throwable t) {
            Logger.log("Audio load error " + s, t);
            DetailLog.toast(DetailLog.AUDIO, this, "Cannot play " + titleAt(i), Toast.LENGTH_LONG).show();
            if (list.size() > 1 && i < list.size() - 1) {
                final int n = i + 1;
                handler.post(new Runnable() {
                    @Override public void run() { playIndex(n); }
                });
            }
        }
        refresh();
    }

    /** Keeps the processor awake while music plays with the screen off. */
    private void wake(boolean on) {
        try {
            if (wake == null) {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FileManager:music");
                wake.setReferenceCounted(false);
            }
            if (on && !wake.isHeld()) wake.acquire(6L * 60 * 60 * 1000);
            else if (!on && wake.isHeld()) wake.release();
        } catch (Throwable t) {
            Logger.log("wake lock error", t);
        }
    }

    /** Song title and artist from the tags of the file (read by the engine when the file is opened). */
    private void readMeta() {
        if (mp == null) return;
        String t = mp.getMetaTitle();
        String a = mp.getMetaArtist();
        boolean changed = (t == null ? metaTitle != null : !t.equals(metaTitle))
                || (a == null ? metaArtist != null : !a.equals(metaArtist));
        if (changed) {
            metaTitle = t;
            metaArtist = a;
            refresh();
        }
    }

    private void requestFocus() {
        try {
            audio.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
        } catch (Throwable ignored) {
        }
    }

    private void restoreResume() {
        if (resumeKey == null || length < LONG_AUDIO_MS) return;
        long pos = PlayerPrefs.getResume(this, resumeKey);
        if (pos > 5000 && pos < length - 10000) {
            mp.seekTo(pos);
        }
    }

    private void saveResume() {
        if (resumeKey == null || mp == null || length < LONG_AUDIO_MS) return;
        long t = mp.getTimeMs();
        if (t <= 0) t = lastTime;
        PlayerPrefs.setResume(this, resumeKey, t > length - 10000 ? 0 : t);
    }

    private void onTrackEnded() {
        if (mp == null) return;
        ended = true;
        if (resumeKey != null) PlayerPrefs.setResume(this, resumeKey, 0);
        if (abA >= 0 && abB > abA) {   // part B is at the very end of the track
            ended = false;
            mp.seekTo(abA);
            mp.play();
            return;
        }
        if (repeat == 2) {
            playIndex(index);
        } else if (shuffle && list.size() > 1) {
            int r = randomOther();
            if (r < 0) {
                refresh();
                return;
            }
            history.add(index);
            playIndex(r);
        } else if (index < list.size() - 1) {
            history.add(index);
            playIndex(index + 1);
        } else if (repeat == 1 && !list.isEmpty()) {
            history.add(index);
            playIndex(0);
        } else {
            refresh();   // end of the list: stays paused at the end
        }
    }

    private void onTrackError() {
        Logger.log("Audio error event for " + titleAt(index));
        DetailLog.toast(DetailLog.AUDIO, this, "Cannot play " + titleAt(index), Toast.LENGTH_LONG).show();
        if (list.size() > 1 && index < list.size() - 1) playIndex(index + 1);
        else refresh();
    }

    private int randomOther() {
        List<Integer> left = new ArrayList<Integer>();
        for (int i = 0; i < list.size(); i++) if (i != index && !played.contains(i)) left.add(i);
        if (left.isEmpty()) {
            if (repeat != 1) return -1;   // every track was heard once
            played.clear();
            for (int i = 0; i < list.size(); i++) if (i != index) left.add(i);
        }
        return left.get(random.nextInt(left.size()));
    }

    // ------------------------------------------------------------------ controls (used by the screen too)

    /** false when the audio engine could not start on this phone. */
    boolean engineOk() {
        return mp != null;
    }

    boolean isPlaying() {
        return mp != null && mp.isPlaying();
    }

    void play() {
        DetailLog.add(DetailLog.AUDIO, "Play");
        if (mp == null) return;
        if (ended) {
            playIndex(index);
            return;
        }
        requestFocus();
        mp.play();
    }

    void pause() {
        DetailLog.add(DetailLog.AUDIO, "Pause");
        pausedByFocus = false;   // a pause by the person must stay a pause
        if (mp != null) mp.pause();   // also while the file is still opening
        saveResume();
    }

    void toggle() {
        if (isPlaying()) pause();
        else play();
    }

    /** Returns false when there is no next track. */
    boolean next() {
        DetailLog.add(DetailLog.AUDIO, "Next track");
        if (list.isEmpty()) return false;
        int n;
        if (shuffle && list.size() > 1) {
            n = randomOther();
            if (n < 0) return false;
        }
        else if (index < list.size() - 1) n = index + 1;
        else if (repeat == 1) n = 0;
        else return false;
        history.add(index);
        playIndex(n);
        return true;
    }

    void prev() {
        DetailLog.add(DetailLog.AUDIO, "Previous track");
        if (mp == null || list.isEmpty()) return;
        if (mp.getTimeMs() > 3000 || (history.isEmpty() && index <= 0 && (repeat != 1 || list.size() < 2))) {
            seekTo(0);
            return;
        }
        int n;
        if (!history.isEmpty()) n = history.remove(history.size() - 1);
        else n = index > 0 ? index - 1 : list.size() - 1;
        playIndex(n);
    }

    void seekBy(long delta) {
        if (mp == null) return;
        long t = Math.max(0, mp.getTimeMs() + delta);
        if (length > 0 && t > length) t = length;
        ended = false;
        mp.seekTo(t);
        refresh();
    }

    void seekTo(long ms) {
        DetailLog.add(DetailLog.AUDIO, "Seek to " + ms / 1000 + " seconds");
        if (mp == null) return;
        long t = Math.max(0, ms);
        if (length > 0 && t > length) t = length;
        ended = false;
        mp.seekTo(t);
        refresh();
    }

    void jumpTo(int i) {
        if (i >= 0 && i < list.size()) {
            history.add(index);
            playIndex(i);
        }
    }

    long time() {
        return mp == null ? 0 : mp.getTimeMs();
    }

    long length() {
        return length;
    }

    int index() {
        return index;
    }

    int count() {
        return list.size();
    }

    String currentTitle() {
        String file = titleAt(index);
        if (metaTitle == null) return file;
        return metaArtist == null ? metaTitle : metaTitle + ", " + metaArtist;
    }

    String titleAt(int i) {
        if (i < 0 || i >= list.size()) return "Nothing is playing";
        String s = list.get(i);
        String n;
        if (s.startsWith("content://")) {
            n = Uri.parse(s).getLastPathSegment();
        } else {
            n = new File(s).getName();
        }
        if (n == null) return "Audio";
        int dot = n.lastIndexOf('.');
        return dot > 0 ? n.substring(0, dot) : n;
    }

    /** File path or content:// address of the track that is playing, or null. */
    String currentEntry() {
        return index >= 0 && index < list.size() ? list.get(index) : null;
    }

    boolean isShuffle() {
        return shuffle;
    }

    void setShuffle(boolean on) {
        DetailLog.add(DetailLog.AUDIO, "Shuffle " + (on ? "on" : "off"));
        getSharedPreferences("audio", MODE_PRIVATE).edit().putBoolean("shuffle", on).apply();
        played.clear();
        played.add(index);
        shuffle = on;
    }

    int repeatMode() {
        return repeat;
    }

    void setRepeatMode(int m) {
        DetailLog.add(DetailLog.AUDIO, "Repeat mode: " + (m == 1 ? "all tracks" : m == 2 ? "this track" : "off"));
        getSharedPreferences("audio", MODE_PRIVATE).edit().putInt("repeat", m).apply();
        repeat = m;
    }

    float speed() {
        return speed;
    }

    void setSpeed(float s) {
        DetailLog.add(DetailLog.AUDIO, "Speed " + s + "x");
        getSharedPreferences("audio", MODE_PRIVATE).edit().putFloat("speed", s).apply();
        speed = s;
        if (mp != null) mp.setSpeed(s);
        if (session != null) refresh();
    }

    int eqPreset() {
        return eqPreset;
    }

    void setEqPreset(int preset) {
        DetailLog.add(DetailLog.AUDIO, "Equalizer " + (preset < 0 ? "off" : "preset " + (preset + 1)));
        getSharedPreferences("audio", MODE_PRIVATE).edit().putInt("eq", preset).apply();
        eqPreset = preset;
        if (mp != null) mp.setEqPreset(preset);
    }

    List<FmTrack> audioTracks() {
        return mp == null ? null : mp.getAudioTracks();
    }

    int audioTrack() {
        return mp == null ? -1 : mp.getAudioTrack();
    }

    void setAudioTrack(int id) {
        DetailLog.add(DetailLog.AUDIO, "Audio track " + id);
        if (mp != null) mp.setAudioTrack(id);
    }

    /** Audio delay in microseconds (the screen shows milliseconds). */
    long audioDelay() {
        return mp == null ? 0 : mp.getAudioDelayMs() * 1000;
    }

    void setAudioDelay(long micros) {
        if (mp != null) mp.setAudioDelayMs(micros / 1000);
    }

    long step() {
        return PlayerPrefs.seekStepSec(this) * 1000L;
    }

    void setBoost(int percent) {
        DetailLog.add(DetailLog.AUDIO, "Sound boost " + percent + " percent");
        PlayerPrefs.setBoostPercent(this, percent);
        if (mp != null) mp.setBoost(percent / 100f);
    }

    void setSleepMinutes(int minutes) {
        DetailLog.add(DetailLog.AUDIO, "Sleep timer " + minutes + " minutes");
        sleepAt = minutes <= 0 ? 0 : System.currentTimeMillis() + minutes * 60000L;
    }

    long sleepLeftMinutes() {
        return sleepAt <= 0 ? 0 : Math.max(0, (sleepAt - System.currentTimeMillis()) / 60000) + 1;
    }

    void setA() {
        abA = time();
        abB = -1;
    }

    boolean setB() {
        long t = time();
        if (abA < 0 || t <= abA) return false;
        abB = t;
        return true;
    }

    void clearAb() {
        abA = -1;
        abB = -1;
    }

    long abA() {
        return abA;
    }

    long abB() {
        return abB;
    }

    // ------------------------------------------------------------------ housekeeping

    private void tick() {
        if (mp == null) return;
        if (abA >= 0 && abB > abA && mp.getTimeMs() >= abB) seekTo(abA);   // also updates the lock screen
        if (sleepAt > 0 && System.currentTimeMillis() >= sleepAt) {
            sleepAt = 0;
            pause();
            DetailLog.toast(DetailLog.AUDIO, this, "Sleep timer: music paused", Toast.LENGTH_LONG).show();
        }
        long now = System.currentTimeMillis();
        if (mp.isPlaying() && now - lastSaved > 15000) {
            lastSaved = now;
            saveResume();
        }
    }

    // ------------------------------------------------------------------ notification and lock screen

    private PendingIntent actionIntent(String action, int code) {
        Intent i = new Intent(this, AudioService.class).setAction(action);
        return PendingIntent.getService(this, code, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private Notification.Action action(int icon, String title, String act, int code) {
        return new Notification.Action.Builder(Icon.createWithResource(this, icon), title, actionIntent(act, code)).build();
    }

    private Notification buildNotification() {
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        Intent open = new Intent(this, AudioPlayerActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent content = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        boolean playing = isPlaying();
        b.setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle(currentTitle())
                .setContentText(list.isEmpty() ? "" : "Track " + (index + 1) + " of " + list.size())
                .setContentIntent(content)
                .setOngoing(playing)
                .setShowWhen(false)
                .setVisibility(Notification.VISIBILITY_PUBLIC);
        b.addAction(action(android.R.drawable.ic_media_previous, "Previous", ACTION_PREV, 1));
        b.addAction(action(playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                playing ? "Pause" : "Play", ACTION_TOGGLE, 2));
        b.addAction(action(android.R.drawable.ic_media_next, "Next", ACTION_NEXT, 3));
        b.addAction(action(android.R.drawable.ic_menu_close_clear_cancel, "Stop", ACTION_STOP, 4));
        Notification.MediaStyle style = new Notification.MediaStyle().setShowActionsInCompactView(0, 1, 2);
        if (session != null) style.setMediaSession(session.getSessionToken());
        b.setStyle(style);
        return b.build();
    }

    private void goForeground() {
        try {
            Notification n = buildNotification();
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            } else {
                startForeground(NOTIF_ID, n);
            }
        } catch (Throwable t) {
            Logger.log("startForeground error", t);
        }
    }

    /** Updates the notification, the lock screen and the headset controls. */
    private void refresh() {
        if (stopped) return;
        try {
            ((NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE)).notify(NOTIF_ID, buildNotification());
        } catch (Throwable ignored) {
        }
        if (session == null) return;
        try {
            session.setMetadata(new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, currentTitle())
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, length)
                    .build());
            int st = isPlaying() ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED;
            session.setPlaybackState(new PlaybackState.Builder()
                    .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                            | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                            | PlaybackState.ACTION_FAST_FORWARD | PlaybackState.ACTION_REWIND
                            | PlaybackState.ACTION_STOP | PlaybackState.ACTION_SEEK_TO)
                    .setState(st, time(), isPlaying() ? speed : 0f)
                    .build());
        } catch (Throwable t) {
            Logger.log("Session update error", t);
        }
    }
}
