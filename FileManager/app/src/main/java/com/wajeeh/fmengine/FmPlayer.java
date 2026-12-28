package com.wajeeh.fmengine;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.view.Surface;

import com.wajeeh.filemanager.Logger;
import com.wajeeh.fmplayer.FmEqualizer;
import com.wajeeh.fmplayer.FmPcm;
import com.wajeeh.fmplayer.FmTimeStretch;
import com.wajeeh.fmplayer.LangNames;
import com.wajeeh.fmplayer.SubtitleFinder;
import com.wajeeh.fmplayer.SubtitleParser;
import com.wajeeh.fmplayer.SubtitleTrack;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Our own media player engine (no third-party code). It reads the file with the phone's MediaExtractor, decodes with
 * the phone's MediaCodec, plays sound with AudioTrack, and does everything else itself: the clock and the
 * picture / sound synchronisation, seeking, speed change without pitch change (FmTimeStretch), equalizer,
 * audio and subtitle delay, audio track choice, subtitle files (srt, vtt, ass) and subtitles inside the video.
 *
 * Which formats play depends on the decoders of the phone (mp4, mkv, webm, 3gp, ts, mp3, aac, flac, ogg, opus, wav ...).
 * All listener calls come on the main thread. All methods can be called from the main thread.
 */
public final class FmPlayer {

    public interface Listener {
        void onPrepared(long lengthMs);

        void onPlayingChanged(boolean playing);

        void onEnded();

        void onError(String message);

        /** Something the user should know, but playing goes on (for example: the picture cannot be shown). */
        void onMessage(String message);

        void onVideoSize(int width, int height);

        void onSubtitle(String textOrNull);

        void onTracksChanged();
    }

    private static final class Seek {
        final int id;
        final long us;

        Seek(int id, long us) {
            this.id = id;
            this.us = us;
        }
    }

    private static final class Seg {
        final long startHead;
        final long mediaUs;
        final float speed;

        Seg(long startHead, long mediaUs, float speed) {
            this.startHead = startHead;
            this.mediaUs = mediaUs;
            this.speed = speed;
        }
    }

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final HandlerThread thread;
    private final Handler ctl;
    private volatile Listener listener;
    private volatile boolean released = false;
    private volatile int openGen = 0;

    // source
    private Uri uri;
    private String path;

    // state
    private volatile boolean prepared = false;
    private volatile boolean ended = false;
    private volatile boolean playWhenReady = false;
    private boolean lastNotifiedPlaying = false;
    private volatile long lengthUs = 0;
    private volatile long pendingSeekUs = -1;
    private int seekToken = 0;
    private volatile float speed = 1f;
    private volatile float volume = 1f;
    private volatile float boost = 1f;

    // picture by picture stepping and chapters
    private volatile long lastShownUs = -1;       // time of the last picture that was shown
    private volatile long frameCursorUs = -1;     // the picture that stepping has asked for (while it is being shown)
    private final Object indexLock = new Object();
    private long[] frameTimes = null;             // times of all pictures in order, built the first time they are needed
    private int frameGen = -1;
    private volatile List<FmChapters.Chapter> chapters = Collections.emptyList();   // software gain above 100 percent (1 to 3), applied to the sound before it is played
    private volatile long audioDelayUs = 0;
    private volatile long subDelayUs = 0;
    private volatile boolean preferHw = true;
    private volatile Surface surface;
    private volatile String metaTitle, metaArtist;
    private volatile String infoText = "";

    // tracks
    private final Object tracksLock = new Object();
    private final List<FmTrack> audioTracks = new ArrayList<FmTrack>();
    private final List<FmTrack> subTracks = new ArrayList<FmTrack>();
    private final Map<Integer, SubtitleTrack> subData = new HashMap<Integer, SubtitleTrack>();
    private final Map<Integer, byte[]> subRaw = new HashMap<Integer, byte[]>();
    private final Map<Integer, String> subFileName = new HashMap<Integer, String>();
    private final Map<Integer, String> subMime = new HashMap<Integer, String>();
    private int nextExternalId = 1000;
    private volatile int videoIndex = -1;
    private volatile int audioId = -1;
    private volatile int subId = -1;
    private volatile String subEncoding = "";
    private String lastSubText = null;
    private int videoDispW = 0, videoDispH = 0;

    // clock
    private final Object clockLock = new Object();
    private boolean cRunning = false;
    private long cBaseUs = 0;
    private long cBaseNs = 0;
    private float cSpeed = 1f;

    // pipelines
    private final Object pipeLock = new Object();
    private volatile AudioPipe audioPipe;
    private volatile VideoPipe videoPipe;
    private volatile Seek req = new Seek(0, 0);
    private int seekCounter = 0;

    private final FmEqualizer eq = new FmEqualizer();

    public FmPlayer(Context c) {
        app = c.getApplicationContext();
        thread = new HandlerThread("FmPlayer-control");
        thread.start();
        ctl = new Handler(thread.getLooper());
    }

    public void setListener(Listener l) {
        listener = l;
    }

    // ------------------------------------------------------------------ main thread helpers

    private void postMain(final Runnable r) {
        final int g = openGen;
        main.post(new Runnable() {
            @Override public void run() {
                if (g != openGen || released) return;
                r.run();
            }
        });
    }

    private void message(final String m) {
        postMain(new Runnable() {
            @Override public void run() {
                Listener l = listener;
                if (l != null) l.onMessage(m);
            }
        });
    }

    private void error(final String m) {
        postMain(new Runnable() {
            @Override public void run() {
                Listener l = listener;
                if (l != null) l.onError(m);
            }
        });
    }

    private void notifyPlaying() {
        final boolean now = isPlaying();
        if (now == lastNotifiedPlaying) return;
        lastNotifiedPlaying = now;
        postMain(new Runnable() {
            @Override public void run() {
                Listener l = listener;
                if (l != null) l.onPlayingChanged(now);
            }
        });
    }

    // ------------------------------------------------------------------ public controls

    /** Opens a file or address. Playing starts after play() is called. startMs: where to begin. */
    public void open(final Uri u, final long startMs) {
        playWhenReady = false;
        prepared = false;
        ended = false;
        synchronized (this) {
            seekToken++;
            pendingSeekUs = -1;
        }
        ctl.removeCallbacksAndMessages(null);
        ctl.post(new Runnable() {
            @Override public void run() {
                doOpen(u, startMs * 1000L);
            }
        });
    }

    public void play() {
        frameCursorUs = -1;
        playWhenReady = true;
        ctl.post(new Runnable() {
            @Override public void run() {
                if (!prepared) return;
                if (ended) doSeek(0);
                clockPlay();
                notifyPlaying();
            }
        });
    }

    public void pause() {
        playWhenReady = false;
        ctl.post(new Runnable() {
            @Override public void run() {
                clockPause();
                notifyPlaying();
            }
        });
    }

    public boolean isPlaying() {
        return playWhenReady && prepared && !ended && !released;
    }

    public void seekTo(final long ms) {
        frameCursorUs = -1;
        lastShownUs = -1;
        seekToUs(Math.max(0, ms) * 1000L);
    }

    private void seekToUs(final long usIn) {
        final long us = Math.max(0, usIn);
        final int token;
        synchronized (this) {
            token = ++seekToken;
            pendingSeekUs = us;   // getTimeMs() shows this place at once, before the engine has finished the seek
        }
        ctl.post(new Runnable() {
            @Override public void run() {
                if (prepared) doSeek(us);
                synchronized (FmPlayer.this) {
                    if (token == seekToken) pendingSeekUs = -1;
                }
            }
        });
    }

    /** Chapters of the file (empty if it has none or they are not read yet). */
    public List<FmChapters.Chapter> getChapters() {
        return chapters;
    }

    /**
     * Pauses and moves one picture forward (dir greater than 0) or one picture back (dir less than 0),
     * exactly one picture at a time. The first time, the times of all pictures are read from the file
     * (a few seconds for a long film). The result is announced with the picture number and its time.
     * Returns false if the file has no picture.
     */
    public boolean stepFrame(final int dir) {
        if (!prepared || videoIndex < 0 || released) return false;
        final boolean wasPlaying = isPlaying();
        pause();
        final int gen = openGen;
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    long[] times = ensureFrameIndex(gen);
                    if (gen != openGen || released) return;
                    if (times == null || times.length == 0) {
                        message("Picture by picture is not possible for this video");
                        return;
                    }
                    int cur;
                    long cursor = frameCursorUs;
                    long shown = lastShownUs;
                    if (cursor >= 0 || (!wasPlaying && shown >= 0)) {
                        long base = cursor >= 0 ? cursor : shown;
                        int i = lowerBound(times, base);          // first picture at or after base
                        cur = (i < times.length && times[i] == base) ? i : i - 1;
                    } else {
                        long clock = positionUs();
                        int i = lowerBound(times, clock);
                        if (wasPlaying) cur = (i < times.length && times[i] == clock) ? i : i - 1;   // the picture on the screen now
                        else cur = i;                                                                  // the picture a seek is about to show
                    }
                    if (cur < 0) cur = 0;
                    if (cur >= times.length) cur = times.length - 1;
                    int target = cur + (dir > 0 ? 1 : -1);
                    FrameFilter filter = frameFilter;   // pass over pictures that the editor has deleted
                    while (filter != null && target >= 0 && target < times.length && !filter.kept(times[target])) {
                        target += dir > 0 ? 1 : -1;
                    }
                    if (target >= times.length) {
                        message("This is the last picture");
                        return;
                    }
                    if (target < 0) {
                        message("This is the first picture");
                        return;
                    }
                    frameCursorUs = times[target];
                    seekToUs(times[target]);
                    message("Picture " + (target + 1) + " of " + times.length + ", at " + preciseTime(times[target]));
                } catch (Throwable t) {
                    Logger.log("Picture step error", t);
                    message("Picture by picture is not possible for this video");
                }
            }
        }, "FmFrameStep").start();
        return true;
    }

    /** Says which picture times picture-by-picture may show. */
    public interface FrameFilter {
        boolean kept(long us);
    }

    private volatile FrameFilter frameFilter;
    private volatile boolean exactSeek;

    /** MP3 sound only: find a place by counting from the start instead of estimating it (editor's Trim). */
    public void setExactSeek(boolean on) {
        exactSeek = on;
    }

    /** null = every picture. */
    public void setFrameFilter(FrameFilter f) {
        frameFilter = f;
    }

    private static int lowerBound(long[] a, long key) {
        int lo = 0, hi = a.length;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (a[mid] < key) lo = mid + 1;
            else hi = mid;
        }
        return lo;
    }

    private static String preciseTime(long us) {
        long ms = Math.max(0, us) / 1000;
        long h = ms / 3600000, m = (ms / 60000) % 60, sec = (ms / 1000) % 60, milli = ms % 1000;
        return h > 0 ? String.format(Locale.US, "%d:%02d:%02d.%03d", h, m, sec, milli)
                : String.format(Locale.US, "%d:%02d.%03d", m, sec, milli);
    }

    /** Reads the time of every picture of the video track (once per opened file), sorted in showing order. */
    private long[] ensureFrameIndex(int gen) {
        synchronized (indexLock) {
            if (frameTimes != null && frameGen == gen) return frameTimes;
            if (gen != openGen) return null;
            message("Getting ready for picture by picture, please wait");
            MediaExtractor ex = null;
            try {
                ex = newExtractor();
                ex.selectTrack(videoIndex);
                long[] a = new long[8192];
                int n = 0;
                long t;
                while ((t = ex.getSampleTime()) >= 0 && n < 5000000) {
                    if (n == a.length) a = Arrays.copyOf(a, n * 2);
                    a[n++] = t;
                    if (!ex.advance()) break;
                }
                a = Arrays.copyOf(a, n);
                Arrays.sort(a);
                int m = 0;
                for (int i = 0; i < n; i++) {
                    if (m == 0 || a[i] != a[m - 1]) a[m++] = a[i];
                }
                frameTimes = Arrays.copyOf(a, m);
                frameGen = gen;
                return frameTimes;
            } catch (Throwable t) {
                Logger.log("Picture index error", t);
                return null;
            } finally {
                if (ex != null) ex.release();
            }
        }
    }

    /** The playing time in milliseconds. */
    public long getTimeMs() {
        if (!prepared) return 0;
        long pend = pendingSeekUs;
        long us = pend >= 0 ? pend : positionUs();
        long len = lengthUs;
        if (len > 0 && us > len) us = len;
        if (us < 0) us = 0;
        return us / 1000;
    }

    public long getLengthMs() {
        return lengthUs / 1000;
    }

    public void setSpeed(final float s) {
        ctl.post(new Runnable() {
            @Override public void run() {
                synchronized (clockLock) {
                    long pos = positionUs();
                    cBaseUs = pos;
                    cBaseNs = System.nanoTime();
                    cSpeed = s;
                }
                speed = s;
            }
        });
    }

    public float getSpeed() {
        return speed;
    }

    /** 0 to 1. */
    public void setVolume(float v) {
        volume = Math.max(0f, Math.min(1f, v));
        AudioPipe a = audioPipe;
        if (a != null) a.applyVolume();
    }

    public float getVolume() {
        return volume;
    }

    /**
     * Makes quiet videos louder than the normal 100 percent: 1 = normal, 2 = twice as loud, up to 3.
     * The gain is done on the decoded sound; loud peaks are rounded off softly so they do not crackle.
     */
    public void setBoost(float b) {
        boost = Math.max(1f, Math.min(3f, b));
    }

    public float getBoost() {
        return boost;
    }

    /** Positive: the sound comes later than the picture. */
    public void setAudioDelayMs(long ms) {
        audioDelayUs = ms * 1000L;
    }

    public long getAudioDelayMs() {
        return audioDelayUs / 1000;
    }

    /** Positive: the subtitles come later. */
    public void setSubtitleDelayMs(long ms) {
        subDelayUs = ms * 1000L;
    }

    public long getSubtitleDelayMs() {
        return subDelayUs / 1000;
    }

    public void setEqPreset(int preset) {
        eq.setPreset(preset);
    }

    public int getEqPreset() {
        return eq.getPreset();
    }

    public boolean hasVideo() {
        return videoIndex >= 0;
    }

    public boolean hasAudio() {
        return audioId >= 0;
    }

    public String getMetaTitle() {
        return metaTitle;
    }

    public String getMetaArtist() {
        return metaArtist;
    }

    public String getInfo() {
        return infoText;
    }

    public boolean isPreferHardware() {
        return preferHw;
    }

    /** Takes effect for the picture straight away (the picture decoder is started again at the same place). */
    public void setPreferHardware(boolean hw) {
        preferHw = hw;
        ctl.post(new Runnable() {
            @Override public void run() {
                synchronized (pipeLock) {
                    if (!prepared || videoIndex < 0 || surface == null) return;
                    long pos = positionUs();
                    stopVideoLocked();
                    startVideoLocked(pos);
                }
            }
        });
    }

    public void setSurface(Surface s) {
        if (s == null) {
            surface = null;
            synchronized (pipeLock) {
                stopVideoLocked();   // must be finished before the screen takes the surface away
            }
            return;
        }
        surface = s;
        ctl.post(new Runnable() {
            @Override public void run() {
                synchronized (pipeLock) {
                    if (prepared && videoIndex >= 0 && videoPipe == null && surface != null && !released) {
                        startVideoLocked(positionUs());
                    }
                }
            }
        });
    }

    public void release() {
        if (released) return;
        released = true;
        listener = null;
        main.removeCallbacks(subTick);
        ctl.removeCallbacksAndMessages(null);
        ctl.post(new Runnable() {
            @Override public void run() {
                synchronized (pipeLock) {
                    stopPipesLocked();
                }
                thread.quitSafely();
            }
        });
    }

    // ------------------------------------------------------------------ tracks and subtitles

    public List<FmTrack> getAudioTracks() {
        synchronized (tracksLock) {
            return new ArrayList<FmTrack>(audioTracks);
        }
    }

    public int getAudioTrack() {
        return audioId;
    }

    public void setAudioTrack(final int id) {
        ctl.post(new Runnable() {
            @Override public void run() {
                boolean ok = false;
                synchronized (tracksLock) {
                    for (FmTrack t : audioTracks) if (t.id == id) ok = true;
                }
                if (!ok || !prepared) return;
                synchronized (pipeLock) {
                    long pos = positionUs();
                    synchronized (clockLock) {
                        cBaseUs = pos;
                        cBaseNs = System.nanoTime();
                    }
                    stopAudioLocked();
                    audioId = id;
                    startAudioLocked(pos);
                }
            }
        });
    }

    public List<FmTrack> getSubtitleTracks() {
        synchronized (tracksLock) {
            return new ArrayList<FmTrack>(subTracks);
        }
    }

    /** -1 means subtitles are off. */
    public int getSubtitleTrack() {
        return subId;
    }

    public void setSubtitleTrack(final int id) {
        subId = id;
        lastSubText = null;
        main.removeCallbacks(subTick);
        if (id < 0) {
            Listener l = listener;
            if (l != null) l.onSubtitle(null);
            return;
        }
        boolean loaded;
        synchronized (tracksLock) {
            loaded = subData.containsKey(id);
        }
        if (!loaded) {
            ctl.post(new Runnable() {
                @Override public void run() {
                    loadEmbeddedSubtitle(id);
                }
            });
        }
        main.post(subTick);
    }

    /** Adds a subtitle file (srt, vtt, ass, ssa). Returns the track id, or -1 when the file has no subtitles. */
    public int addSubtitleFile(String name, byte[] data) {
        SubtitleTrack t = SubtitleParser.parse(data, name, subEncoding);
        if (t == null) return -1;
        int id;
        synchronized (tracksLock) {
            id = nextExternalId++;
            subData.put(id, t);
            subRaw.put(id, data);
            subFileName.put(id, name);
            subTracks.add(new FmTrack(id, "File: " + name, null, null, true));
        }
        return id;
    }

    /** Text encoding of subtitle files: "" is automatic. The subtitle files already loaded are read again. */
    public void setSubtitleEncoding(String enc) {
        subEncoding = enc == null ? "" : enc;
        synchronized (tracksLock) {
            for (Map.Entry<Integer, byte[]> e : subRaw.entrySet()) {
                SubtitleTrack t = SubtitleParser.parse(e.getValue(), subFileName.get(e.getKey()), subEncoding);
                if (t != null) subData.put(e.getKey(), t);
            }
        }
        lastSubText = null;
    }

    private final Runnable subTick = new Runnable() {
        @Override public void run() {
            if (released) return;
            int id = subId;
            if (id < 0) return;
            SubtitleTrack t;
            synchronized (tracksLock) {
                t = subData.get(id);
            }
            String text = null;
            if (t != null && prepared) text = t.textAt(getTimeMs() - subDelayUs / 1000);
            if (text == null ? lastSubText != null : !text.equals(lastSubText)) {
                lastSubText = text;
                Listener l = listener;
                if (l != null) l.onSubtitle(text);
            }
            main.postDelayed(this, 100);
        }
    };

    private void loadEmbeddedSubtitle(int id) {
        MediaExtractor ex = null;
        try {
            String mime;
            synchronized (tracksLock) {
                mime = subMime.get(id);
            }
            ex = newExtractor();
            ex.selectTrack(id);
            long[] starts = new long[256];
            String[] texts = new String[256];
            int n = 0;
            ByteBuffer buf = ByteBuffer.allocate(64 * 1024);
            byte[] bytes = new byte[64 * 1024];
            while (n < 50000) {
                buf.clear();
                int size = ex.readSampleData(buf, 0);
                if (size < 0) break;
                buf.position(0);
                buf.get(bytes, 0, Math.min(size, bytes.length));
                String text = SubtitleParser.textFromSample(mime, bytes, Math.min(size, bytes.length));
                if (text != null) {
                    if (n == starts.length) {
                        starts = java.util.Arrays.copyOf(starts, n * 2);
                        texts = java.util.Arrays.copyOf(texts, n * 2);
                    }
                    starts[n] = ex.getSampleTime() / 1000;
                    texts[n] = text;
                    n++;
                }
                ex.advance();
            }
            SubtitleTrack t = SubtitleTrack.fromSamples(starts, texts, n);
            synchronized (tracksLock) {
                subData.put(id, t);
            }
        } catch (Throwable t) {
            message("The subtitles inside this video could not be read");
        } finally {
            if (ex != null) ex.release();
        }
    }

    // ------------------------------------------------------------------ opening

    private MediaExtractor newExtractor() throws IOException {
        MediaExtractor e = new MediaExtractor();
        try {
            if (path != null) e.setDataSource(path);
            else e.setDataSource(app, uri, null);
        } catch (Throwable t) {
            e.release();
            throw new IOException("Cannot open the file: " + t);
        }
        return e;
    }

    private static boolean isTextMime(String m) {
        String s = m.toLowerCase(Locale.ROOT);
        return s.startsWith("text/") || s.contains("subrip") || s.contains("ssa") || s.contains("vtt") || s.contains("tx3g");
    }

    private static String channelName(int ch) {
        switch (ch) {
            case 1: return "mono";
            case 2: return "stereo";
            case 6: return "5.1";
            case 8: return "7.1";
            default: return ch + " channels";
        }
    }

    private static String codecName(String mime) {
        String m = mime.toLowerCase(Locale.ROOT);
        int slash = m.indexOf('/');
        String s = slash >= 0 ? m.substring(slash + 1) : m;
        if (s.equals("mp4a-latm")) return "AAC";
        if (s.equals("mpeg")) return "MP3";
        if (s.equals("ac3")) return "AC-3";
        if (s.equals("eac3")) return "E-AC-3";
        if (s.equals("avc")) return "H.264";
        if (s.equals("hevc")) return "H.265";
        if (s.equals("x-ms-wma") || s.contains("wma")) return "WMA";
        return s.toUpperCase(Locale.ROOT);
    }

    private void doOpen(Uri u, long startUs) {
        synchronized (pipeLock) {
            stopPipesLocked();
        }
        openGen++;
        main.removeCallbacks(subTick);
        synchronized (tracksLock) {
            audioTracks.clear();
            subTracks.clear();
            subData.clear();
            subRaw.clear();
            subFileName.clear();
            subMime.clear();
        }
        lengthUs = 0;
        lastShownUs = -1;
        frameCursorUs = -1;
        chapters = Collections.emptyList();
        videoIndex = -1;
        audioId = -1;
        subId = -1;
        lastSubText = null;
        metaTitle = null;
        metaArtist = null;
        videoDispW = 0;
        videoDispH = 0;
        ended = false;
        prepared = false;
        lastNotifiedPlaying = false;
        synchronized (clockLock) {
            cRunning = false;
            cBaseUs = 0;
            cBaseNs = System.nanoTime();
            cSpeed = speed;
        }
        uri = u;
        path = null;
        if (u.getScheme() == null) path = u.toString();
        else if ("file".equals(u.getScheme())) path = u.getPath();

        MediaExtractor ex = null;
        try {
            ex = newExtractor();
            int n = ex.getTrackCount();
            long durUs = 0;
            StringBuilder info = new StringBuilder();
            int audioCount = 0;
            for (int i = 0; i < n; i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String mime = f.containsKey(MediaFormat.KEY_MIME) ? f.getString(MediaFormat.KEY_MIME) : null;
                if (mime == null) continue;
                if (f.containsKey(MediaFormat.KEY_DURATION)) durUs = Math.max(durUs, f.getLong(MediaFormat.KEY_DURATION));
                String lang = f.containsKey(MediaFormat.KEY_LANGUAGE) ? f.getString(MediaFormat.KEY_LANGUAGE) : null;
                String langName = LangNames.name(lang);
                if (mime.startsWith("video/")) {
                    if (videoIndex < 0) {
                        videoIndex = i;
                        info.append("Picture: ").append(codecName(mime));
                        if (f.containsKey(MediaFormat.KEY_WIDTH) && f.containsKey(MediaFormat.KEY_HEIGHT)) {
                            info.append(", ").append(f.getInteger(MediaFormat.KEY_WIDTH)).append("x")
                                    .append(f.getInteger(MediaFormat.KEY_HEIGHT));
                        }
                        if (f.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                            try {
                                info.append(", ").append(Math.round(f.getInteger(MediaFormat.KEY_FRAME_RATE))).append(" fps");
                            } catch (Throwable ignored) {
                                // frame rate stored as a decimal number
                            }
                        }
                        info.append("\n");
                    }
                } else if (mime.startsWith("audio/")) {
                    audioCount++;
                    StringBuilder nm = new StringBuilder("Audio " + audioCount);
                    if (langName != null) nm.append(", ").append(langName);
                    if (f.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                        nm.append(", ").append(channelName(f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)));
                    }
                    nm.append(", ").append(codecName(mime));
                    synchronized (tracksLock) {
                        audioTracks.add(new FmTrack(i, nm.toString(), lang, mime, false));
                    }
                    info.append("Sound ").append(audioCount).append(": ").append(codecName(mime));
                    if (f.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        info.append(", ").append(f.getInteger(MediaFormat.KEY_SAMPLE_RATE)).append(" Hz");
                    }
                    info.append("\n");
                } else if (isTextMime(mime)) {
                    int count;
                    synchronized (tracksLock) {
                        count = subTracks.size() + 1;
                        subTracks.add(new FmTrack(i, "Subtitles " + count + (langName != null ? ", " + langName : ""),
                                lang, mime, false));
                        subMime.put(i, mime);
                    }
                }
            }
            ex.release();
            ex = null;

            synchronized (tracksLock) {
                if (!audioTracks.isEmpty()) audioId = audioTracks.get(0).id;
            }

            // title, artist and length from the tags of the file
            MediaMetadataRetriever mmr = new MediaMetadataRetriever();
            try {
                if (path != null) mmr.setDataSource(path);
                else mmr.setDataSource(app, uri);
                String t = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE);
                String a = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST);
                if (t != null && t.trim().length() > 0) metaTitle = t.trim();
                if (a != null && a.trim().length() > 0) metaArtist = a.trim();
                if (durUs <= 0) {
                    String d = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
                    if (d != null) durUs = Long.parseLong(d) * 1000L;
                }
            } catch (Throwable ignored) {
                // tags are optional
            } finally {
                try {
                    mmr.release();
                } catch (Throwable ignored) {
                    // nothing to do
                }
            }
            lengthUs = durUs;
            infoText = info.toString();

            if (videoIndex < 0 && audioId < 0) {
                error("This file has no picture or sound that this phone can play");
                return;
            }

            // subtitle files next to the video are loaded, and the first one is switched on
            if (path != null && videoIndex >= 0) {
                int first = -1;
                for (File sf : SubtitleFinder.find(new File(path))) {
                    try {
                        byte[] data = readAll(sf);
                        int id = addSubtitleFile(sf.getName(), data);
                        if (id >= 0 && first < 0) first = id;
                    } catch (Throwable ignored) {
                        // a file that cannot be read is skipped
                    }
                }
                if (first >= 0) {
                    final int pick = first;
                    final String nm;
                    synchronized (tracksLock) {
                        nm = subFileName.get(pick);
                    }
                    main.post(new Runnable() {
                        @Override public void run() {
                            if (released) return;
                            setSubtitleTrack(pick);
                            Listener l = listener;
                            if (l != null) l.onMessage("Subtitles loaded: " + nm);
                        }
                    });
                }
            }
        } catch (Throwable t) {
            if (ex != null) ex.release();
            error("This file cannot be opened: " + t.getMessage());
            return;
        }

        prepared = true;
        final int chapterGen = openGen;
        final Uri chapterUri = u;
        final String chapterPath = path;
        new Thread(new Runnable() {
            @Override public void run() {
                List<FmChapters.Chapter> l = FmChapters.read(app, chapterUri, chapterPath);
                if (chapterGen != openGen || released) return;
                chapters = l;
                if (!l.isEmpty()) {
                    postMain(new Runnable() {
                        @Override public void run() {
                            Listener ll = listener;
                            if (ll != null) ll.onTracksChanged();
                        }
                    });
                }
            }
        }, "FmChapters").start();
        final long len = lengthUs / 1000;
        postMain(new Runnable() {
            @Override public void run() {
                Listener l = listener;
                if (l != null) l.onPrepared(len);
            }
        });
        synchronized (pipeLock) {
            startPipesLocked(Math.max(0, startUs));
        }
        notifyPlaying();
    }

    private static byte[] readAll(File f) throws IOException {
        java.io.FileInputStream in = new java.io.FileInputStream(f);
        try {
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[16384];
            int n;
            while ((n = in.read(b)) > 0 && bo.size() < 8 * 1024 * 1024) bo.write(b, 0, n);
            return bo.toByteArray();
        } finally {
            in.close();
        }
    }

    // ------------------------------------------------------------------ clock

    /** The playing position in microseconds: the sound decides when there is sound, else the system clock. */
    private long positionUs() {
        AudioPipe a = audioPipe;
        if (a != null && a.started && !a.finished) {
            long p = a.positionUs();
            if (p >= 0) return p;
        }
        synchronized (clockLock) {
            if (!cRunning) return cBaseUs;
            return cBaseUs + (long) ((System.nanoTime() - cBaseNs) / 1000.0 * cSpeed);
        }
    }

    private long syncClockUs() {
        long p = positionUs();
        AudioPipe a = audioPipe;
        if (a != null && a.started && !a.finished) p += audioDelayUs;
        return p;
    }

    private void clockSet(long us) {
        synchronized (clockLock) {
            cBaseUs = us;
            cBaseNs = System.nanoTime();
            cSpeed = speed;
            cRunning = playWhenReady;
        }
    }

    private void clockPause() {
        synchronized (clockLock) {
            long pos = positionUs();
            cBaseUs = pos;
            cBaseNs = System.nanoTime();
            cRunning = false;
        }
    }

    private void clockPlay() {
        synchronized (clockLock) {
            cBaseNs = System.nanoTime();
            cSpeed = speed;
            cRunning = true;
        }
    }

    // ------------------------------------------------------------------ pipelines

    private void startPipesLocked(long posUs) {
        stopPipesLocked();
        if (lengthUs > 0 && posUs > lengthUs) posUs = lengthUs;
        req = new Seek(++seekCounter, posUs);
        ended = false;
        clockSet(posUs);
        startAudioLocked(posUs);
        startVideoLocked(posUs);
    }

    private void startAudioLocked(long posUs) {
        if (audioId < 0 || released) return;
        AudioPipe a = new AudioPipe(audioId, posUs);
        audioPipe = a;
        a.thread.start();
    }

    private void startVideoLocked(long posUs) {
        if (videoIndex < 0 || surface == null || released) return;
        VideoPipe v = new VideoPipe(videoIndex, posUs);
        videoPipe = v;
        v.thread.start();
    }

    private void stopAudioLocked() {
        AudioPipe a = audioPipe;
        audioPipe = null;
        if (a != null) {
            a.stop = true;
            joinQuiet(a.thread);
        }
    }

    private void stopVideoLocked() {
        VideoPipe v = videoPipe;
        videoPipe = null;
        if (v != null) {
            v.stop = true;
            joinQuiet(v.thread);
        }
    }

    private void stopPipesLocked() {
        AudioPipe a = audioPipe;
        VideoPipe v = videoPipe;
        audioPipe = null;
        videoPipe = null;
        if (a != null) a.stop = true;
        if (v != null) v.stop = true;
        if (a != null) joinQuiet(a.thread);
        if (v != null) joinQuiet(v.thread);
    }

    private static void joinQuiet(Thread t) {
        if (t == Thread.currentThread()) return;
        try {
            t.join(3000);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    private static void sleepQuiet(long ms) {
        try {
            Thread.sleep(Math.max(1, ms));
        } catch (InterruptedException ignored) {
            // the loops check their stop flags every few milliseconds
        }
    }

    private void doSeek(long posUs) {
        if (posUs < 0) posUs = 0;
        if (lengthUs > 0 && posUs > lengthUs) posUs = lengthUs;
        synchronized (pipeLock) {
            AudioPipe a = audioPipe;
            if (a != null) a.started = false;
            clockSet(posUs);
            ended = false;
            req = new Seek(++seekCounter, posUs);
            if (audioPipe == null && videoPipe == null) {
                if (surface != null) startVideoLocked(posUs);
                if (audioId >= 0) startAudioLocked(posUs);
            }
        }
        notifyPlaying();
    }

    /** Called by the pipelines (any thread) when they reached the end of the file. */
    private void pipeEnded() {
        ctl.post(new Runnable() {
            @Override public void run() {
                AudioPipe a = audioPipe;
                VideoPipe v = videoPipe;
                if (a == null && v == null) return;
                if (a != null && !a.finished) return;
                if (v != null && !v.finished) return;
                if (ended) return;
                ended = true;
                long len = lengthUs;
                synchronized (clockLock) {
                    cBaseUs = len > 0 ? len : positionUs();
                    cBaseNs = System.nanoTime();
                    cRunning = false;
                }
                playWhenReady = false;
                notifyPlaying();
                postMain(new Runnable() {
                    @Override public void run() {
                        Listener l = listener;
                        if (l != null) l.onEnded();
                    }
                });
            }
        });
    }

    private void pipeFailed(final Object pipe, final boolean isVideo, final String why) {
        ctl.post(new Runnable() {
            @Override public void run() {
                synchronized (pipeLock) {
                    if (isVideo) {
                        if (videoPipe != pipe) return;
                        videoPipe = null;
                        if (audioPipe != null) message("The picture cannot be shown on this phone (" + why + "). Playing the sound only.");
                        else error(why);
                    } else {
                        if (audioPipe != pipe) return;
                        long pos = positionUs();
                        audioPipe = null;
                        synchronized (clockLock) {
                            cBaseUs = pos;
                            cBaseNs = System.nanoTime();
                            cRunning = playWhenReady;
                        }
                        if (videoPipe != null) message("The sound cannot be played on this phone (" + why + "). Playing the picture only.");
                        else error(why);
                    }
                }
            }
        });
    }

    private void videoSizeKnown(final int w, final int h) {
        if (w <= 0 || h <= 0 || (w == videoDispW && h == videoDispH)) return;
        videoDispW = w;
        videoDispH = h;
        postMain(new Runnable() {
            @Override public void run() {
                Listener l = listener;
                if (l != null) l.onVideoSize(w, h);
            }
        });
    }

    // ------------------------------------------------------------------ decoders

    private static boolean isSoftwareCodec(MediaCodecInfo i) {
        if (Build.VERSION.SDK_INT >= 29) return i.isSoftwareOnly();
        String n = i.getName().toLowerCase(Locale.ROOT);
        return n.startsWith("omx.google.") || n.startsWith("c2.android.");
    }

    /** Starts a decoder for the format. Tries all decoders of the phone, the preferred kind first. */
    private static MediaCodec openDecoder(MediaFormat fmt, Surface sf, boolean hwFirst) throws IOException {
        String mime = fmt.getString(MediaFormat.KEY_MIME);
        List<MediaCodecInfo> hw = new ArrayList<MediaCodecInfo>();
        List<MediaCodecInfo> sw = new ArrayList<MediaCodecInfo>();
        for (MediaCodecInfo info : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
            if (info.isEncoder()) continue;
            if (info.getName().toLowerCase(Locale.ROOT).contains(".secure")) continue;
            boolean ok = false;
            for (String t : info.getSupportedTypes()) if (t.equalsIgnoreCase(mime)) ok = true;
            if (!ok) continue;
            if (isSoftwareCodec(info)) sw.add(info);
            else hw.add(info);
        }
        List<MediaCodecInfo> order = new ArrayList<MediaCodecInfo>();
        order.addAll(hwFirst ? hw : sw);
        order.addAll(hwFirst ? sw : hw);
        Throwable last = null;
        for (MediaCodecInfo info : order) {
            MediaCodec c = null;
            try {
                c = MediaCodec.createByCodecName(info.getName());
                c.configure(fmt, sf, null, 0);
                c.start();
                return c;
            } catch (Throwable t) {
                last = t;
                if (c != null) {
                    try {
                        c.release();
                    } catch (Throwable ignored) {
                        // nothing to do
                    }
                }
            }
        }
        if (order.isEmpty()) throw new IOException("this phone has no decoder for " + codecName(mime));
        throw new IOException("the decoder for " + codecName(mime) + " does not start: " + last);
    }

    // ------------------------------------------------------------------ audio pipeline

    private final class AudioPipe implements Runnable {
        final int index;
        final Thread thread;
        volatile boolean stop = false;
        volatile boolean started = false;   // the clock of this pipeline is valid
        volatile boolean finished = false;
        private final long startUs;
        private Seek cur;

        private AudioTrack track;
        private volatile boolean trackPlaying = false;
        private volatile long framesWritten = 0;
        private final ArrayList<Seg> segs = new ArrayList<Seg>();
        private int sampleRate = 44100, chIn = 2, chOut = 2, enc = FmPcm.ENC_16BIT;
        private boolean formatKnown = false;
        private FmTimeStretch stretch;
        private float curSpeed = 1f;
        private boolean needBase = true;
        private long dropUntilUs = 0;
        private int prerollFrames = 0;
        private byte[] raw = new byte[0];
        private short[] shorts = new short[0];
        private short[] mixed = new short[0];
        private short[] stretched = new short[0];

        AudioPipe(int index, long startUs) {
            this.index = index;
            this.startUs = startUs;
            this.cur = req;
            this.thread = new Thread(this, "FmAudio");
        }

        /** Gain above 100 percent with a soft knee: samples above 70 percent of full scale are compressed, never cut flat. */
        private void applyBoost(short[] d, int from, int count) {
            float g = boost;
            if (g <= 1.001f) return;
            final float knee = 0.7f * 32767f;
            final float room = 32767f - knee;
            int end = from + count;
            for (int k = from; k < end; k++) {
                float v = d[k] * g;
                float a = v < 0 ? -v : v;
                if (a > knee) {
                    float over = (a - knee) / room;                 // 0 at the knee, grows with the overshoot
                    a = knee + room * (over / (1f + over));         // approaches full scale smoothly
                }
                if (a > 32767f) a = 32767f;
                d[k] = (short) (v < 0 ? -a : a);
            }
        }

        void applyVolume() {
            AudioTrack t = track;
            if (t == null) return;
            try {
                t.setVolume(volume);
            } catch (Throwable ignored) {
                // released at the same moment
            }
        }

        long positionUs() {
            AudioTrack t = track;
            if (t == null || sampleRate <= 0) return -1;
            try {
                long head = t.getPlaybackHeadPosition() & 0xFFFFFFFFL;
                long written = framesWritten;
                if (head > written) head = written;
                Seg s;
                synchronized (segs) {
                    if (segs.isEmpty()) return -1;
                    s = segs.get(segs.size() - 1);
                    for (int i = segs.size() - 1; i >= 0; i--) {
                        if (segs.get(i).startHead <= head) {
                            s = segs.get(i);
                            break;
                        }
                    }
                }
                return s.mediaUs + (long) ((head - s.startHead) * 1000000.0 * s.speed / sampleRate);
            } catch (Throwable e) {
                return -1;
            }
        }

        private long mediaAt(long frames) {
            synchronized (segs) {
                Seg s = segs.get(segs.size() - 1);
                return s.mediaUs + (long) ((frames - s.startHead) * 1000000.0 * s.speed / sampleRate);
            }
        }

        private void closeTrack() {
            AudioTrack t = track;
            track = null;
            trackPlaying = false;
            if (t != null) {
                try {
                    t.pause();
                } catch (Throwable ignored) {
                    // already stopped
                }
                try {
                    t.release();
                } catch (Throwable ignored) {
                    // already released
                }
            }
        }

        private void seekSound(MediaExtractor ex, MediaFormat fmt, long us) {
            if (!exactSeek || !"audio/mpeg".equals(fmt.getString(MediaFormat.KEY_MIME))) {
                ex.seekTo(us, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                return;
            }
            ex.seekTo(0, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            Seek wanted = req;
            int n = 0;
            // a little before the place, so the decoder has settled when it gets there
            while (ex.getSampleTime() >= 0 && ex.getSampleTime() < us - 200000 && ex.advance()) {
                if ((++n & 255) == 0 && (stop || req != wanted)) return;   // a newer move is waiting
            }
        }

        private void begin(long targetUs) {
            started = false;
            finished = false;
            closeTrack();
            framesWritten = 0;
            synchronized (segs) {
                segs.clear();
            }
            needBase = true;
            dropUntilUs = targetUs;
            curSpeed = 1f;
            if (stretch != null) stretch.reset();
        }

        private void ensureTrack() throws IOException {
            if (track != null) return;
            AudioAttributes aa = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(videoIndex >= 0 ? AudioAttributes.CONTENT_TYPE_MOVIE : AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build();
            int mask = chOut == 1 ? AudioFormat.CHANNEL_OUT_MONO : AudioFormat.CHANNEL_OUT_STEREO;
            AudioFormat af = new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate).setChannelMask(mask).build();
            int min = AudioTrack.getMinBufferSize(sampleRate, mask, AudioFormat.ENCODING_PCM_16BIT);
            int want = sampleRate * chOut * 2 / 2;   // half a second
            int size = Math.max(min > 0 ? min * 2 : 0, want);
            AudioTrack t = new AudioTrack(aa, af, size, AudioTrack.MODE_STREAM, AudioManager.AUDIO_SESSION_ID_GENERATE);
            if (t.getState() != AudioTrack.STATE_INITIALIZED) {
                t.release();
                throw new IOException("the sound output could not start");
            }
            try {
                t.setVolume(volume);
            } catch (Throwable ignored) {
                // volume stays at full
            }
            track = t;
            trackPlaying = false;
            prerollFrames = Math.min(sampleRate / 5, size / (chOut * 2) / 2);
            eq.configure(sampleRate, chOut);
        }

        private void syncPlayState() {
            AudioTrack t = track;
            if (t == null) return;
            try {
                if (!playWhenReady && trackPlaying) {
                    t.pause();
                    trackPlaying = false;
                }
            } catch (Throwable ignored) {
                // released
            }
        }

        private void maybeStartTrack(boolean force) {
            AudioTrack t = track;
            if (t == null || trackPlaying || !playWhenReady) return;
            if (!force && framesWritten < prerollFrames) return;
            try {
                t.play();
                trackPlaying = true;
            } catch (Throwable ignored) {
                // released
            }
        }

        /** Writes the samples to the sound output. Returns false when this chunk was abandoned (seek or stop). */
        private boolean writeAll(short[] buf, int off, int frames) throws IOException {
            int total = frames * chOut;
            int done = 0;
            while (done < total) {
                if (stop || req != cur) return false;
                syncPlayState();
                AudioTrack t = track;
                if (t == null) return false;
                int n = t.write(buf, off + done, total - done, AudioTrack.WRITE_NON_BLOCKING);
                if (n < 0) throw new IOException("sound output error " + n);
                if (n == 0) {
                    maybeStartTrack(true);
                    sleepQuiet(4);
                    continue;
                }
                done += n;
                framesWritten += n / chOut;
                maybeStartTrack(false);
            }
            return true;
        }

        private boolean writeStretched(int maxFramesPerRead) throws IOException {
            while (stretch.available() > 0) {
                int got = stretch.read(stretched, 0, maxFramesPerRead);
                if (got <= 0) break;
                if (!writeAll(stretched, 0, got)) return false;
            }
            return true;
        }

        private void setupFormat(MediaFormat of) {
            sampleRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
            chIn = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
            enc = of.containsKey(MediaFormat.KEY_PCM_ENCODING) ? of.getInteger(MediaFormat.KEY_PCM_ENCODING)
                    : FmPcm.ENC_16BIT;
            chOut = chIn == 1 ? 1 : 2;
            stretch = new FmTimeStretch(sampleRate, chOut);
            stretched = new short[4096 * chOut];
            formatKnown = true;
            closeTrack();
            needBase = true;
            synchronized (segs) {
                segs.clear();
            }
            framesWritten = 0;
            curSpeed = 1f;
        }

        /** Returns false when the chunk was abandoned. */
        private boolean processPcm(int size, long ptsUs) throws IOException {
            int bps = FmPcm.bytesPerSample(enc);
            int samples = size / bps;
            int frames = samples / chIn;
            if (frames <= 0) return true;
            if (shorts.length < samples) shorts = new short[samples];
            FmPcm.toShorts(raw, 0, size, enc, shorts, 0);
            int skip = 0;
            long chunkUs = ptsUs;
            if (needBase) {
                long endUs = ptsUs + frames * 1000000L / sampleRate;
                if (endUs <= dropUntilUs) return true;   // before the place we seek to
                if (ptsUs < dropUntilUs) skip = (int) ((dropUntilUs - ptsUs) * sampleRate / 1000000L);
                if (skip >= frames) return true;
                chunkUs = ptsUs + skip * 1000000L / sampleRate;
                ensureTrack();
                synchronized (segs) {
                    segs.clear();
                    segs.add(new Seg(0, chunkUs, 1f));
                }
                curSpeed = 1f;
                needBase = false;
                started = true;
            }
            int n = frames - skip;
            short[] data;
            int off;
            if (chIn > 2) {
                if (mixed.length < n * 2) mixed = new short[n * 2];
                FmPcm.downmixToStereo(shorts, skip * chIn, n, chIn, mixed, 0);
                data = mixed;
                off = 0;
            } else {
                data = shorts;
                off = skip * chIn;
            }
            eq.process(data, off, n * chOut);
            applyBoost(data, off, n * chOut);

            // speed changes
            float sp = speed;
            if (sp != curSpeed) {
                if (curSpeed != 1f && sp == 1f) {
                    stretch.flush();
                    if (!writeStretched(4096)) return false;
                    stretch.reset();
                }
                long wf = framesWritten;
                long mediaNow = curSpeed == 1f ? chunkUs : mediaAt(wf);
                synchronized (segs) {
                    segs.add(new Seg(wf, mediaNow, sp));
                }
                if (sp != 1f) {
                    if (curSpeed == 1f) stretch.reset();
                    stretch.setSpeed(sp);
                }
                curSpeed = sp;
            }
            if (curSpeed == 1f) {
                return writeAll(data, off, n);
            }
            if (off != 0) {
                short[] tmp = new short[n * chOut];
                System.arraycopy(data, off, tmp, 0, n * chOut);
                stretch.write(tmp, 0, n);
            } else {
                stretch.write(data, 0, n);
            }
            return writeStretched(4096);
        }

        @Override
        public void run() {
            MediaExtractor ex = null;
            MediaCodec codec = null;
            try {
                ex = newExtractor();
                ex.selectTrack(index);
                MediaFormat fmt = ex.getTrackFormat(index);
                codec = openDecoder(fmt, null, false);
                MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
                seekSound(ex, fmt, startUs);
                begin(startUs);
                boolean eosIn = false, eosOut = false;
                while (!stop) {
                    Seek r = req;
                    if (r != cur) {
                        cur = r;
                        codec.flush();
                        seekSound(ex, fmt, r.us);
                        begin(r.us);
                        eosIn = false;
                        eosOut = false;
                        continue;
                    }
                    syncPlayState();          // pause and resume are applied in every round
                    maybeStartTrack(false);
                    if (eosOut) {
                        sleepQuiet(15);
                        continue;
                    }
                    boolean fed = false;
                    if (!eosIn) {
                        int ii = codec.dequeueInputBuffer(0);
                        if (ii >= 0) {
                            ByteBuffer ib = codec.getInputBuffer(ii);
                            int size = ex.readSampleData(ib, 0);
                            if (size < 0) {
                                codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                                eosIn = true;
                            } else {
                                codec.queueInputBuffer(ii, 0, size, ex.getSampleTime(), 0);
                                ex.advance();
                            }
                            fed = true;
                        }
                    }
                    int oi = codec.dequeueOutputBuffer(info, fed ? 0 : 8000);
                    if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        setupFormat(codec.getOutputFormat());
                    } else if (oi >= 0) {
                        boolean eos = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                        int size = info.size;
                        boolean ok = true;
                        if (size > 0 && formatKnown) {
                            ByteBuffer ob = codec.getOutputBuffer(oi);
                            if (raw.length < size) raw = new byte[size];
                            ob.position(info.offset);
                            ob.limit(info.offset + size);
                            ob.get(raw, 0, size);
                            codec.releaseOutputBuffer(oi, false);
                            ok = processPcm(size, info.presentationTimeUs);
                        } else {
                            codec.releaseOutputBuffer(oi, false);
                        }
                        if (!ok) continue;   // seek or stop: the loop top deals with it
                        if (eos) {
                            if (!drainAtEnd()) continue;
                            eosOut = true;
                        }
                    }
                }
            } catch (Throwable t) {
                if (!stop) {
                    Logger.log("Audio pipeline error", t);
                    pipeFailed(this, false, String.valueOf(t.getMessage()));
                }
            } finally {
                closeTrack();
                if (codec != null) {
                    try {
                        codec.stop();
                    } catch (Throwable ignored) {
                        // already stopped
                    }
                    try {
                        codec.release();
                    } catch (Throwable ignored) {
                        // already released
                    }
                }
                if (ex != null) ex.release();
            }
        }

        /** At the end of the file: gives the last part, waits until everything is played, then reports the end. */
        private boolean drainAtEnd() throws IOException {
            if (curSpeed != 1f && stretch != null) {
                stretch.flush();
                if (!writeStretched(4096)) return false;
            }
            long lastHead = -1;
            long lastChange = System.nanoTime();
            while (!stop && req == cur) {
                AudioTrack t = track;
                if (t == null) break;
                maybeStartTrack(true);
                syncPlayState();
                long head = t.getPlaybackHeadPosition() & 0xFFFFFFFFL;
                if (head >= framesWritten - sampleRate / 50) break;
                if (head != lastHead) {
                    lastHead = head;
                    lastChange = System.nanoTime();
                } else if (trackPlaying && System.nanoTime() - lastChange > 700000000L) {
                    break;   // the output stopped moving: it has played all it can
                }
                sleepQuiet(10);
            }
            if (stop || req != cur) return false;
            long end = positionUs();
            synchronized (clockLock) {
                cBaseUs = end >= 0 ? end : cBaseUs;
                cBaseNs = System.nanoTime();
                cSpeed = speed;
                cRunning = playWhenReady;
            }
            finished = true;
            pipeEnded();
            return true;
        }
    }

    // ------------------------------------------------------------------ video pipeline

    private final class VideoPipe implements Runnable {
        final int index;
        final Thread thread;
        volatile boolean stop = false;
        volatile boolean finished = false;
        private final long startUs;
        private Seek cur;
        private int rotation = 0;
        private float pixelRatio = 1f;

        VideoPipe(int index, long startUs) {
            this.index = index;
            this.startUs = startUs;
            this.cur = req;
            this.thread = new Thread(this, "FmVideo");
        }

        private void reportSize(MediaFormat f) {
            int w = f.containsKey(MediaFormat.KEY_WIDTH) ? f.getInteger(MediaFormat.KEY_WIDTH) : 0;
            int h = f.containsKey(MediaFormat.KEY_HEIGHT) ? f.getInteger(MediaFormat.KEY_HEIGHT) : 0;
            if (f.containsKey("crop-left") && f.containsKey("crop-right") && f.containsKey("crop-top")
                    && f.containsKey("crop-bottom")) {
                w = f.getInteger("crop-right") - f.getInteger("crop-left") + 1;
                h = f.getInteger("crop-bottom") - f.getInteger("crop-top") + 1;
            }
            if (w <= 0 || h <= 0) return;
            int dw = Math.round(w * pixelRatio);
            if (rotation == 90 || rotation == 270) videoSizeKnown(h, dw);
            else videoSizeKnown(dw, h);
        }

        @Override
        public void run() {
            MediaExtractor ex = null;
            MediaCodec codec = null;
            try {
                ex = newExtractor();
                ex.selectTrack(index);
                MediaFormat fmt = ex.getTrackFormat(index);
                if (fmt.containsKey(MediaFormat.KEY_ROTATION)) rotation = ((fmt.getInteger(MediaFormat.KEY_ROTATION) % 360) + 360) % 360;
                int sw = 0, sh = 0;
                if (fmt.containsKey("sar-width")) sw = fmt.getInteger("sar-width");
                if (fmt.containsKey("sar-height")) sh = fmt.getInteger("sar-height");
                if (sw > 0 && sh > 0) pixelRatio = sw / (float) sh;
                Surface sf = surface;
                if (sf == null || !sf.isValid()) throw new IOException("there is no screen to show the picture on");
                codec = openDecoder(fmt, sf, preferHw);
                reportSize(fmt);
                MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
                ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                long dropUntil = startUs;
                boolean first = true, eosIn = false, eosOut = false;
                int lateDrops = 0;
                long waitedForAudio = 0;
                while (!stop) {
                    Seek r = req;
                    if (r != cur) {
                        cur = r;
                        codec.flush();
                        ex.seekTo(r.us, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                        dropUntil = r.us;
                        first = true;
                        eosIn = false;
                        eosOut = false;
                        finished = false;
                        lateDrops = 0;
                        waitedForAudio = 0;
                        continue;
                    }
                    if (eosOut) {
                        sleepQuiet(15);
                        continue;
                    }
                    boolean fed = false;
                    if (!eosIn) {
                        int ii = codec.dequeueInputBuffer(0);
                        if (ii >= 0) {
                            ByteBuffer ib = codec.getInputBuffer(ii);
                            int size = ex.readSampleData(ib, 0);
                            if (size < 0) {
                                codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                                eosIn = true;
                            } else {
                                codec.queueInputBuffer(ii, 0, size, ex.getSampleTime(), 0);
                                ex.advance();
                            }
                            fed = true;
                        }
                    }
                    int oi = codec.dequeueOutputBuffer(info, fed ? 0 : 8000);
                    if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        reportSize(codec.getOutputFormat());
                        continue;
                    }
                    if (oi < 0) continue;
                    boolean eos = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                    long pts = info.presentationTimeUs;
                    if (info.size <= 0 || pts < dropUntil) {
                        codec.releaseOutputBuffer(oi, false);
                    } else if (first) {
                        codec.releaseOutputBuffer(oi, true);   // the first picture after a seek shows at once, even when paused
                        lastShownUs = pts;
                        first = false;
                        if (audioPipe == null) {
                            // no sound: the clock starts with the first picture (decoding needs some time to start)
                            synchronized (clockLock) {
                                cBaseUs = pts;
                                cBaseNs = System.nanoTime();
                            }
                        }
                    } else {
                        int decision = 0;
                        long delayRealUs = 0;
                        for (;;) {
                            if (stop || req != cur) {
                                decision = 2;
                                break;
                            }
                            if (!playWhenReady) {
                                sleepQuiet(10);
                                continue;
                            }
                            AudioPipe a = audioPipe;
                            if (a != null && !a.started && !a.finished && waitedForAudio < 1500) {
                                sleepQuiet(5);
                                waitedForAudio += 5;
                                continue;
                            }
                            long delay = pts - syncClockUs();
                            delayRealUs = (long) (delay / Math.max(0.1f, speed));
                            if (delayRealUs > 30000) {
                                sleepQuiet(Math.min(15, (delayRealUs - 25000) / 1000));
                                continue;
                            }
                            decision = (delayRealUs < -150000 && lateDrops < 6) ? 1 : 0;
                            break;
                        }
                        if (decision == 0) {
                            lateDrops = 0;
                            codec.releaseOutputBuffer(oi, System.nanoTime() + Math.max(0, delayRealUs) * 1000L);
                            lastShownUs = pts;
                        } else {
                            if (decision == 1) lateDrops++;
                            codec.releaseOutputBuffer(oi, false);
                        }
                        if (decision == 2) continue;
                    }
                    if (eos) {
                        eosOut = true;
                        finished = true;
                        pipeEnded();
                    }
                }
            } catch (Throwable t) {
                if (!stop) {
                    Logger.log("Video pipeline error", t);
                    pipeFailed(this, true, String.valueOf(t.getMessage()));
                }
            } finally {
                if (codec != null) {
                    try {
                        codec.stop();
                    } catch (Throwable ignored) {
                        // already stopped
                    }
                    try {
                        codec.release();
                    } catch (Throwable ignored) {
                        // already released
                    }
                }
                if (ex != null) ex.release();
            }
        }
    }
}
