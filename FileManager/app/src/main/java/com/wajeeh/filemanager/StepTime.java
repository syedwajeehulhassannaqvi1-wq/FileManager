package com.wajeeh.filemanager;

/** Marker step arithmetic: one unit at a time, always inside the allowed limits. No Android classes. */
public final class StepTime {
    public static final String[] UNITS = {"Minutes", "Seconds", "Milliseconds"};
    private static final long[] UNIT_MS = {60000, 1000, 1};
    public static final int[] MAX = {30, 60, 1000};

    public static long ms(int unit, int amount) {
        return UNIT_MS[unit] * amount;
    }

    public static long move(long value, long step, int dir, long min, long max) {
        return Math.max(min, Math.min(max, value + dir * step));
    }
}
