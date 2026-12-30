package com.wajeeh.filemanager;

import android.content.Context;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

final class SectionCache {
    private static final String[] TYPES = {"docs", "reading", "audio", "video", "images", "packages"};
    private static final long WARM_GAP_MS = 60000;

    private static boolean warming;
    private static long warmedAt;

    private SectionCache() {
    }

    static Map<String, List<File>> list(Context c, String type, boolean hidden, boolean thorough) {
        Map<String, List<File>> loaded = new TreeMap<String, List<File>>();
        try {
            loaded = MediaIndex.load(c, type, hidden);
            if (hidden && !type.equals("packages")) MediaIndex.addHidden(c, type, loaded);
            if (thorough && type.equals("packages")) {
                MediaIndex.addPackages(c, loaded, hidden);
            }
            SectionFolders.addTo(c, type, loaded);
            if (!hidden) {
                for (String key : new ArrayList<String>(loaded.keySet())) {
                    if (Util.isHiddenPath(key)) loaded.remove(key);
                }
            }
        } catch (Throwable t) {
            Logger.log("List error (" + type + ")", t);
        }
        return loaded;
    }

    static Map<File, Long> times(Map<String, List<File>> groups) {
        Map<File, Long> times = new ConcurrentHashMap<File, Long>();
        for (List<File> l : groups.values()) for (File f : l) times.put(f, BrowserActivity.arrivedAt(f));
        return times;
    }

    private static File file(Context c, String type, boolean hidden) {
        return new File(c.getCacheDir(), "section_" + type + (hidden ? "_h" : "") + ".bin");
    }

    static SectionSnapshot saved(Context c, String type, boolean hidden) {
        return SectionSnapshot.read(file(c, type, hidden));
    }

    static void save(Context c, String type, boolean hidden, Map<String, List<File>> groups, Map<File, Long> times) {
        SectionSnapshot.write(file(c, type, hidden), groups, times);
    }

    static synchronized void warm(final Context c) {
        long now = System.currentTimeMillis();
        if (warming || now - warmedAt < WARM_GAP_MS) return;
        warming = true;
        warmedAt = now;
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                try {
                    for (String type : TYPES) {
                        boolean hidden = Util.showHidden(c, type);
                        Map<String, List<File>> g = list(c, type, hidden, true);
                        save(c, type, hidden, g, times(g));
                        if (type.equals("packages") && !hidden) {
                            Map<String, List<File>> all = list(c, type, true, true);
                            save(c, type, true, all, times(all));
                        }
                    }
                } catch (Throwable e) {
                    Logger.log("Section preload error", e);
                } finally {
                    synchronized (SectionCache.class) {
                        warming = false;
                    }
                }
            }
        });
        t.setPriority(Thread.MIN_PRIORITY + 2);
        t.start();
    }
}
