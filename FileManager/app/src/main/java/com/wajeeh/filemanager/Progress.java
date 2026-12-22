package com.wajeeh.filemanager;

import java.io.File;

/**
 * Real progress of a job (copy, move, extract), counted in bytes that were really processed.
 *
 * - The percentage only ever goes up: 0, 1, 2 ... 99.
 * - 100 is reported only after finish(), i.e. when the work really is complete.
 * - Listener.changed() is called from the working thread, once for every new whole percent
 *   (and, at most about 7 times a second, when only the name of the current item changed).
 *
 * Every entry (file or folder) counts for its size in bytes plus 1, so empty files and empty
 * folders also move the bar. Use sizeOf() to measure something on disk the same way.
 * No Android classes are used here.
 */
public final class Progress {

    public interface Listener {
        /** percent is 0..100. item is the name of what is being processed now (may be empty). */
        void changed(int percent, String item);

        /** true: a question is shown to the person, hide the progress; false: show it again. */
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

    /** Everything that has to be processed, in the units of add() (bytes + 1 per entry). */
    public synchronized void setTotal(long t) {
        total = Math.max(t, 0);
        push(true);
    }

    /** A chunk was processed. */
    public synchronized void add(long n) {
        if (n <= 0 || finished) return;
        done += n;
        push(false);
    }

    /** Everything up to this absolute position is done (used after a skipped or failed item). */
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

    /** The work is really complete: 100%. */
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

    /** Hide / show the progress while a question is on the screen. */
    public void hold(boolean on) {
        if (listener != null) listener.hold(on);
    }

    private void push(boolean force) {
        int p = percent();
        if (p < shown) p = shown;   // never goes back
        long now = System.currentTimeMillis();
        boolean pctChanged = p != shown;
        if (pctChanged || force || (itemDirty && now - lastPush >= 150)) {
            shown = p;
            itemDirty = false;
            lastPush = now;
            if (listener != null) listener.changed(p, item);
        }
    }

    // ------------------------------------------------------------------ measuring

    private static final int MAX_DEPTH = 64;

    /** Size of a file or a whole folder tree in the units of add(): bytes + 1 per file and per folder. */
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

    /** How deep copyRecursive goes (same limit as sizeOf, so the two always agree). */
    static int maxDepth() {
        return MAX_DEPTH;
    }
}
