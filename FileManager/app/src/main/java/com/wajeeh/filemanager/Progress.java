package com.wajeeh.filemanager;

import java.io.File;

public final class Progress {
    public interface Listener {
        void changed(int percent, String item);

        void hold(boolean on);
    }

    private final Listener listener;
    private long total;
    private long done;
    private int shown = -1;
    private boolean finished;
    private boolean itemDirty;
    private String item = "";
    private long lastPush;

    public Progress(Listener listener) {
        this.listener = listener;
    }

    public synchronized void setTotal(long t) {
        total = Math.max(t, 0);
        push(true);
    }

    public synchronized void add(long n) {
        if (n <= 0 || finished) return;
        done += n;
        push(false);
    }

    public synchronized void advanceTo(long absolute) {
        if (finished || absolute <= done) return;
        done = absolute;
        push(false);
    }

    public synchronized void setItem(String name) {
        String n = name == null ? "" : name;
        if (n.equals(item)) return;
        item = n;
        itemDirty = true;
        push(false);
    }

    public synchronized void finish() {
        finished = true;
        done = total;
        push(true);
    }

    public synchronized int percent() {
        if (finished) return 100;
        if (total <= 0) return 0;
        long d = Math.min(done, total);
        int p = (int) (d * 100L / total);
        return Math.min(p, 99);
    }

    public synchronized boolean isFinished() {
        return finished;
    }

    public void hold(boolean on) {
        if (listener != null) listener.hold(on);
    }

    private void push(boolean force) {
        int p = percent();
        if (p < shown) p = shown;
        long now = System.currentTimeMillis();
        boolean pctChanged = p != shown;
        if (pctChanged || force || (itemDirty && now - lastPush >= 150)) {
            shown = p;
            itemDirty = false;
            lastPush = now;
            if (listener != null) listener.changed(p, item);
        }
    }

    private static final int MAX_DEPTH = 64;

    public static long sizeOf(File f) {
        return sizeOf(f, 0);
    }

    private static long sizeOf(File f, int depth) {
        if (f.isDirectory()) {
            long s = 1;
            if (depth >= MAX_DEPTH) return s;
            File[] kids = f.listFiles();
            if (kids != null) {
                for (File k : kids) s += sizeOf(k, depth + 1);
            }
            return s;
        }
        return Math.max(f.length(), 0) + 1;
    }

    static int maxDepth() {
        return MAX_DEPTH;
    }
}
