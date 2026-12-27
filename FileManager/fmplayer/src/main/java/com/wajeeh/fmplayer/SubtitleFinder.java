package com.wajeeh.fmplayer;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** Finds the subtitle files that belong to a video: same name, in the same folder (movie.srt, movie.en.srt ...). */
public final class SubtitleFinder {

    private SubtitleFinder() {
    }

    public static boolean isSubtitleName(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return n.endsWith(".srt") || n.endsWith(".vtt") || n.endsWith(".ass") || n.endsWith(".ssa");
    }

    public static List<File> find(File video) {
        List<File> out = new ArrayList<File>();
        if (video == null) return out;
        File dir = video.getParentFile();
        File[] all = dir == null ? null : dir.listFiles();
        if (all == null) return out;
        String name = video.getName();
        int dot = name.lastIndexOf('.');
        String base = (dot > 0 ? name.substring(0, dot) : name).toLowerCase(Locale.ROOT);
        for (File f : all) {
            if (!f.isFile() || !isSubtitleName(f.getName())) continue;
            String n = f.getName().toLowerCase(Locale.ROOT);
            int d = n.lastIndexOf('.');
            String sub = n.substring(0, d);
            if (sub.equals(base) || sub.startsWith(base + ".")) out.add(f);
        }
        Collections.sort(out, new Comparator<File>() {
            @Override public int compare(File a, File b) {
                return a.getName().compareToIgnoreCase(b.getName());
            }
        });
        return out;
    }
}
