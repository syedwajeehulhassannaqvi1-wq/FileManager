package com.wajeeh.filemanager;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.*;
import android.media.ExifInterface;
import android.widget.Toast;
import java.io.*;
import java.util.*;

/** 360 view, motion photo, and the places and statistics of the photos in one folder. */
final class PhotoMore {

    static void open(final Activity a, final File f) {
        String[] items = {"View as 360 degree photo", "Save the video of a motion photo",
                "Places of the photos in this folder", "Statistics of this folder"};
        new AlertDialog.Builder(a).setTitle("More photo tools")
                .setItems(items, Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        if (w == 0) a.startActivity(new Intent(a, Photo360Activity.class)
                                .putExtra("path", f.getAbsolutePath()));
                        else if (w == 1) motion(a, f);
                        else scan(a, f.getParentFile(), w == 2);
                    }
                })).setNegativeButton("Close", null).show();
    }

    private static void motion(final Activity a, final File f) {
        Work.run(a, "Looking for a video...", new Work.Job() {
            @Override public String run() throws Exception {
                String n = f.getName().toLowerCase(Locale.US);
                if (!n.endsWith(".jpg") && !n.endsWith(".jpeg") || f.length() > 60_000_000L) {
                    return "This is not a motion photo";
                }
                byte[] all = new byte[(int) f.length()];
                try (DataInputStream in = new DataInputStream(new FileInputStream(f))) {
                    in.readFully(all);
                }
                for (int i = 4; i + 8 < all.length; i++) {
                    // an MP4 starts with a small box size (three zero bytes) and the letters ftyp
                    if (all[i] == 'f' && all[i + 1] == 't' && all[i + 2] == 'y' && all[i + 3] == 'p'
                            && all[i - 4] == 0 && all[i - 3] == 0 && all[i - 2] == 0) {
                        File out = Util.uniqueFile(f.getParentFile(),
                                f.getName().substring(0, f.getName().lastIndexOf('.')) + "-motion.mp4");
                        try (OutputStream os = new FileOutputStream(out)) {
                            os.write(all, i - 4, all.length - i + 4);
                        }
                        Util.changeStamp = System.currentTimeMillis();
                        return "Saved: " + out.getName();
                    }
                }
                return "No video was found inside this photo";
            }
        }, null);
    }

    private static void scan(final Activity a, final File folder, final boolean places) {
        final List<File> found = new ArrayList<File>();
        final List<String> lines = new ArrayList<String>();
        Work.run(a, "Reading photos...", new Work.Job() {
            @Override public String run() throws Exception {
                long bytes = 0;
                int count = 0, located = 0;
                TreeMap<String, Integer> months = new TreeMap<String, Integer>(), types = new TreeMap<String, Integer>();
                File[] all = folder.listFiles();
                if (all == null) return "This folder cannot be read";
                Arrays.sort(all);
                for (File x : all) {
                    String type = Util.ext(x.getName()).toLowerCase(Locale.US);
                    if (!x.isFile() || !type.matches("jpe?g|png|webp|gif|bmp|heic")) continue;
                    count++;
                    bytes += x.length();
                    add(types, type);
                    add(months, new java.text.SimpleDateFormat("yyyy-MM", Locale.US).format(new Date(x.lastModified())));
                    float[] at = new float[2];
                    try {
                        if (new ExifInterface(x.getAbsolutePath()).getLatLong(at)) {
                            located++;
                            found.add(x);
                            lines.add(String.format(Locale.US, "%.2f, %.2f: %s", at[0], at[1], x.getName()));
                        }
                    } catch (IOException ignored) {
                    }
                }
                if (!places) {
                    lines.clear();
                    lines.add("Photos: " + count + ", " + Util.humanSize(bytes));
                    lines.add("With location: " + located);
                    for (Map.Entry<String, Integer> e : types.entrySet()) lines.add(e.getKey() + ": " + e.getValue());
                    for (Map.Entry<String, Integer> e : months.entrySet()) lines.add("Month " + e.getKey() + ": " + e.getValue());
                }
                return places ? located + " photos with location" : count + " photos";
            }
        }, new Runnable() {
            @Override public void run() {
                if (lines.isEmpty()) {
                    DetailLog.toast(DetailLog.IMAGE, a, "No photo here has a location", Toast.LENGTH_LONG).show();
                    return;
                }
                if (places) Collections.sort(found, null);
                new AlertDialog.Builder(a).setTitle(places ? "Places" : "Statistics")
                        .setItems(lines.toArray(new String[0]), Tap.w(new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface d, int w) {
                                if (places) a.startActivity(new Intent(a, PictureViewerActivity.class)
                                        .putExtra("path", found.get(w).getAbsolutePath()));
                            }
                        })).setNegativeButton("Close", null).show();
            }
        });
    }

    private static void add(Map<String, Integer> m, String k) {
        m.put(k, m.containsKey(k) ? m.get(k) + 1 : 1);
    }
}
