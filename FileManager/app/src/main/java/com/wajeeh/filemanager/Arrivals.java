package com.wajeeh.filemanager;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Remembers when an item was moved, pasted or saved into a folder, so it can be shown at the top.
 * The file's own date is not changed. No Android classes, so it is tested on a computer.
 */
final class Arrivals {

    /** How long a moved item stays at the top of an ordinary folder. */
    static final long PIN_MS = 24L * 60 * 60 * 1000;
    private static final int MAX = 500;

    private static final Map<String, Long> map = new LinkedHashMap<String, Long>();
    private static File store;

    private Arrivals() {
    }

    static synchronized void init(File file) {
        store = file;
        map.clear();
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(file), "UTF-8"));
            try {
                String line;
                while ((line = r.readLine()) != null) {
                    int t = line.indexOf('\t');
                    if (t > 0) map.put(line.substring(t + 1), Long.parseLong(line.substring(0, t)));
                }
            } finally {
                r.close();
            }
        } catch (Exception ignored) {
            // first start, or an unreadable record: begin empty
        }
    }

    static synchronized void mark(File f) {
        String p = f.getAbsolutePath();
        map.remove(p);   // so the newest is always last, and the oldest is dropped first
        map.put(p, System.currentTimeMillis());
        Iterator<String> it = map.keySet().iterator();
        while (map.size() > MAX && it.hasNext()) {
            it.next();
            it.remove();
        }
        save();
    }

    static synchronized void forget(File f) {
        if (map.remove(f.getAbsolutePath()) != null) save();
    }

    /** When the item arrived, or 0 if it was not recorded. */
    static synchronized long time(File f) {
        Long t = map.get(f.getAbsolutePath());
        return t == null ? 0 : t;
    }

    /** The person chose a sort order for this folder: its items go back to their normal places. */
    static synchronized void unpin(File dir) {
        boolean changed = false;
        Iterator<String> it = map.keySet().iterator();
        while (it.hasNext()) {
            if (dir.getAbsolutePath().equals(new File(it.next()).getParent())) {
                it.remove();
                changed = true;
            }
        }
        if (changed) save();
    }

    private static void save() {
        if (store == null) return;
        try {
            Writer w = new OutputStreamWriter(new FileOutputStream(store), "UTF-8");
            try {
                for (Map.Entry<String, Long> e : map.entrySet()) {
                    if (e.getKey().indexOf('\n') < 0) w.write(e.getValue() + "\t" + e.getKey() + "\n");
                }
            } finally {
                w.close();
            }
        } catch (Exception ignored) {
            // sorting is a convenience: a failed save must never break a move
        }
    }
}
