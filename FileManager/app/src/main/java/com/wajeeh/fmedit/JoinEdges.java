package com.wajeeh.fmedit;

public final class JoinEdges {
    private JoinEdges() {
    }

    private static final int QUIET = 4;

    public static boolean quiet(short[] s, int at, int channels) {
        for (int c = 0; c < channels; c++) if (Math.abs((int) s[at + c]) > QUIET) return false;
        return true;
    }

    public static int rise(short[] s, int at, int frames, int channels, int done, int length) {
        int n = Math.max(0, Math.min(frames, length - done));
        for (int i = 0; i < n; i++) {
            for (int c = 0; c < channels; c++) {
                s[at + i * channels + c] = (short) (s[at + i * channels + c] * (done + i) / length);
            }
        }
        return n;
    }

    public static void fall(byte[] pcm, int from, int to, int channels, int length) {
        int frame = 2 * channels;
        for (int i = 0; i < length && to - (i + 1) * frame >= from; i++) {
            for (int p = to - (i + 1) * frame; p < to - i * frame; p += 2) {
                int v = (short) ((pcm[p] & 255) | (pcm[p + 1] << 8));
                v = v * i / length;
                pcm[p] = (byte) v;
                pcm[p + 1] = (byte) (v >> 8);
            }
        }
    }

    public static int quietTail(byte[] pcm, int from, int to, int channels, int maxFrames) {
        int frame = 2 * channels, cut = 0;
        for (int n = 0; n < maxFrames && to - cut - frame >= from; n++) {
            for (int p = to - cut - frame; p < to - cut; p += 2) {
                int v = (short) ((pcm[p] & 255) | (pcm[p + 1] << 8));
                if (Math.abs(v) > QUIET) return cut;
            }
            cut += frame;
        }
        return cut;
    }
}
