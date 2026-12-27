package com.wajeeh.filemanager;

import android.content.Context;
import android.content.SharedPreferences;

/** Small settings of the players: decoding, subtitles, picture size, and where each video stopped. */
final class PlayerPrefs {

    private PlayerPrefs() {
    }

    private static SharedPreferences p(Context c) {
        return c.getSharedPreferences("player", Context.MODE_PRIVATE);
    }

    static boolean hardwareDecoding(Context c) {
        return p(c).getBoolean("hw", true);
    }

    static void setHardwareDecoding(Context c, boolean v) {
        p(c).edit().putBoolean("hw", v).apply();
    }

    /** Text encoding of subtitle files: "" = automatic, or UTF-8, Windows-1256 ... */
    static String subEncoding(Context c) {
        return p(c).getString("sub_encoding", "");
    }

    static void setSubEncoding(Context c, String v) {
        p(c).edit().putString("sub_encoding", v == null ? "" : v).apply();
    }

    /** true: the screen reader (TalkBack) reads every new subtitle aloud. */
    static boolean subtitlesAloud(Context c) {
        return p(c).getBoolean("subs_aloud", true);
    }

    static void setSubtitlesAloud(Context c, boolean v) {
        p(c).edit().putBoolean("subs_aloud", v).apply();
    }

    /** Picture size: 0 best fit, 1 stretch, 2 fill, 3 16:9, 4 4:3, 5 original. */
    static int pictureMode(Context c) {
        return p(c).getInt("picture_mode", 0);
    }

    static void setPictureMode(Context c, int v) {
        p(c).edit().putInt("picture_mode", v).apply();
    }

    /** Seconds for the Back / Forward buttons, double tap and headset buttons. */
    static int seekStepSec(Context c) {
        return p(c).getInt("seek_step", 10);
    }

    static void setSeekStepSec(Context c, int v) {
        p(c).edit().putInt("seek_step", v).apply();
    }

    /** Sound boost in percent: 100 (normal) up to 300. */
    static int boostPercent(Context c) {
        return p(c).getInt("boost", 100);
    }

    static void setBoostPercent(Context c, int v) {
        p(c).edit().putInt("boost", v).apply();
    }

    /** Screen rotation: 0 automatic, 1 landscape, 2 portrait. */
    static int orientation(Context c) {
        return p(c).getInt("orientation", 0);
    }

    static void setOrientation(Context c, int v) {
        p(c).edit().putInt("orientation", v).apply();
    }

    /** Subtitle look: size index (0 small .. 3 huge), colour index, background index (0 none, 1 dim, 2 solid). */
    static int subSize(Context c) {
        return p(c).getInt("sub_size", 1);
    }

    static void setSubSize(Context c, int v) {
        p(c).edit().putInt("sub_size", v).apply();
    }

    static int subColor(Context c) {
        return p(c).getInt("sub_color", 0);
    }

    static void setSubColor(Context c, int v) {
        p(c).edit().putInt("sub_color", v).apply();
    }

    static int subBackground(Context c) {
        return p(c).getInt("sub_bg", 1);
    }

    static void setSubBackground(Context c, int v) {
        p(c).edit().putInt("sub_bg", v).apply();
    }

    /** Gestures on the picture (double tap, swipe for volume and brightness, hold for double speed). */
    static boolean gestures(Context c) {
        return p(c).getBoolean("gestures", true);
    }

    static void setGestures(Context c, boolean v) {
        p(c).edit().putBoolean("gestures", v).apply();
    }

    static long getResume(Context c, String key) {
        return p(c).getLong("pos_" + key, 0);
    }

    static void setResume(Context c, String key, long ms) {
        SharedPreferences.Editor e = p(c).edit();
        if (ms <= 0) e.remove("pos_" + key);
        else e.putLong("pos_" + key, ms);
        e.apply();
    }
}
