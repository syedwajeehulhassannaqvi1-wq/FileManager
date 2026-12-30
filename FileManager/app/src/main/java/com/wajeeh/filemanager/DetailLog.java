package com.wajeeh.filemanager;

import android.app.Activity;
import android.content.Context;
import android.view.MenuItem;
import android.content.SharedPreferences;
import android.media.MediaScannerConnection;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

public class DetailLog {
    public static final String AUDIO = "Audio Player";
    public static final String VIDEO = "Video Player";
    public static final String EDIT = "Audio and Video Editing";
    public static final String IMAGE = "Images";
    public static final String IMAGE_EDIT = "Image Editing";
    public static final String FILES = "Files and Folders";
    public static final String ARCHIVE = "Zip and Archives";
    public static final String TRIM = "Auto Trim and Audio to Video";
    public static final String DOCS = "Documents and Text";
    public static final String APPS = "Apps";
    public static final String GENERAL = "General and Errors";

    public static final String[] SECTIONS = {FILES, ARCHIVE, TRIM, AUDIO, VIDEO, EDIT, IMAGE, IMAGE_EDIT, DOCS, APPS, GENERAL};

    private static final Pattern NEW_ENTRY = Pattern.compile("^\\d{4}-\\d\\d-\\d\\d \\d\\d:\\d\\d:\\d\\d  .*");

    private static volatile boolean enabled;
    private static Context app;
    private static SharedPreferences prefs;

    static synchronized void init(Context c) {
        try {
            prefs = c.getSharedPreferences("detail_log", Context.MODE_PRIVATE);
            enabled = prefs.getBoolean("enabled", false);
            app = c;
            Logger.mergeOldFiles(c.getFilesDir());
        } catch (Throwable ignored) {
        }
    }

    static boolean isEnabled() {
        return enabled;
    }

    static void setEnabled(boolean on) {
        if (!on) add(GENERAL, "Recording turned off");
        enabled = on;
        if (prefs != null) prefs.edit().putBoolean("enabled", on).apply();
        if (on) add(GENERAL, "Recording turned on");
    }

    static void add(String section, String message) {
        if (!enabled || message == null) return;
        if (Logger.write("[" + section + "]  " + message.replace('\r', ' ').replace('\n', ' '))) scan();
    }

    static long begin(String section, String what) {
        add(section, "STARTED: " + what);
        return System.currentTimeMillis();
    }

    static void worked(String section, String what, long began) {
        add(section, "WORKED: " + what + took(began));
    }

    static void failed(String section, String what, long began, String why) {
        add(section, "NOT WORKING: " + what + took(began) + ". Reason: " + why);
    }

    static void cancelled(String section, String what, long began) {
        add(section, "CANCELLED: " + what + took(began));
    }

    private static String took(long began) {
        return began <= 0 ? "" : " (" + (System.currentTimeMillis() - began) / 1000.0 + " seconds)";
    }

    private static void scan() {
        try {
            MediaScannerConnection.scanFile(app, new String[]{Logger.file().getAbsolutePath()}, null, null);
        } catch (Throwable ignored) {
        }
    }

    static void menu(Activity a, MenuItem item) {
        if (!enabled || item == null || item.getTitle() == null) return;
        add(sectionFor(a), "Menu chosen: " + item.getTitle() + " (" + screenName(a) + ")");
    }

    static String screenName(Activity a) {
        return a.getClass().getSimpleName().replace("Activity", "").replaceAll("(?<=[a-z])(?=[A-Z0-9])", " ");
    }

    static String sectionFor(Activity a) {
        String n = a.getClass().getSimpleName();
        if (n.startsWith("AudioPlayer")) return AUDIO;
        if (n.startsWith("Player")) return VIDEO;
        if (n.startsWith("Studio") || n.startsWith("MediaStudio")) return EDIT;
        if (n.startsWith("ImageEditor")) return IMAGE_EDIT;
        if (n.startsWith("Picture") || n.startsWith("ExternalPicture") || n.startsWith("Slideshow")
                || n.startsWith("Photo")) return IMAGE;
        if (n.startsWith("AutoTrim") || n.startsWith("SlideVideo") || n.startsWith("ImagePick")) return TRIM;
        if (n.startsWith("Pdf") || n.startsWith("Text")) return DOCS;
        if (n.startsWith("Apps")) return APPS;
        return FILES;
    }

    static Toast toast(String section, Context c, CharSequence text, int duration) {
        add(section, String.valueOf(text));
        return Toast.makeText(c, text, duration);
    }

    private static String sectionOf(String entry) {
        for (String s : SECTIONS) {
            if (entry.startsWith("[" + s + "]  ", 21)) return s;
        }
        return GENERAL;
    }

    static List<String> read(String section, int max) {
        ArrayDeque<String> out = new ArrayDeque<String>();
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(Logger.file()), "UTF-8"));
            try {
                StringBuilder entry = new StringBuilder();
                String line;
                do {
                    line = r.readLine();
                    if (line == null || NEW_ENTRY.matcher(line).matches()) {
                        if (entry.length() > 0 && (section == null || section.equals(sectionOf(entry.toString())))) {
                            out.addLast(entry.toString());
                            if (out.size() > max) out.removeFirst();
                        }
                        entry.setLength(0);
                        if (line != null) entry.append(line);
                    } else if (entry.length() < 4000) {
                        entry.append('\n').append(line);
                    }
                } while (line != null);
            } finally {
                r.close();
            }
        } catch (Throwable ignored) {
        }
        return new ArrayList<String>(out);
    }

    static boolean delete() {
        synchronized (Logger.class) {
            File f = Logger.file();
            boolean gone = !f.exists() || f.delete();
            if (gone) {
                Util.changeStamp = System.currentTimeMillis();
                if (app != null) scan();
            }
            return gone;
        }
    }
}
