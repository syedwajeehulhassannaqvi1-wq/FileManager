package com.wajeeh.fmedit;

public final class JoinPlan {
    private JoinPlan() {
    }

    static final long MOST_SOUND_US = 2000000, MOST_PICTURE_US = 500000, MOST_QUIET_US = 100000;

    public static long[] bounds(int at, int count, long pictureEndUs, long soundEndUs, long leadUs, long tailUs) {
        long start = at > 0 && leadUs > 0 && leadUs <= MOST_QUIET_US ? leadUs : 0;
        long end = -1;
        if (at < count - 1 && pictureEndUs > 0 && soundEndUs > 0) {
            long heard = soundEndUs - (tailUs > 0 && tailUs <= MOST_QUIET_US ? tailUs : 0);
            if (heard - pictureEndUs <= MOST_SOUND_US && pictureEndUs - heard <= MOST_PICTURE_US) {
                end = Math.min(pictureEndUs, heard);
            }
        }
        if (end >= 0 && end - start < MOST_PICTURE_US) return new long[]{0, -1};
        return new long[]{start, end};
    }
}
