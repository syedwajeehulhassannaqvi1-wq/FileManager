package com.wajeeh.filemanager;

import android.content.Context;
import android.content.SharedPreferences;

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

    static String subEncoding(Context c) {
        return p(c).getString("sub_encoding", "");
    }

    static void setSubEncoding(Context c, String v) {
        p(c).edit().putString("sub_encoding", v == null ? "" : v).apply();
    }

    static boolean subtitlesAloud(Context c) {
        return p(c).getBoolean("subs_aloud", true);
    }

    static void setSubtitlesAloud(Context c, boolean v) {
        p(c).edit().putBoolean("subs_aloud", v).apply();
    }

    static int pictureMode(Context c) {
        return p(c).getInt("picture_mode", 0);
    }

    static void setPictureMode(Context c, int v) {
        p(c).edit().putInt("picture_mode", v).apply();
    }

    static int seekStepSec(Context c) {
        return p(c).getInt("seek_step", 10);
    }

    static void setSeekStepSec(Context c, int v) {
        p(c).edit().putInt("seek_step", v).apply();
    }

    static int boostPercent(Context c) {
        return p(c).getInt("boost", 100);
    }

    static void setBoostPercent(Context c, int v) {
        p(c).edit().putInt("boost", v).apply();
    }

    static int orientation(Context c) {
        return p(c).getInt("orientation", 0);
    }

    static void setOrientation(Context c, int v) {
        p(c).edit().putInt("orientation", v).apply();
    }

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
