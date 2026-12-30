package com.wajeeh.fmedit;

import java.util.List;

public final class PcmCutter {
    public interface Sink {
        void keep(int from, int frames) throws java.io.IOException;
    }

    private final List<long[]> parts;
    private final int rate;
    private long position;
    private int part = 0;

    public PcmCutter(List<long[]> parts, int rate, long firstFrame) {
        this.parts = parts;
        this.rate = rate;
        this.position = firstFrame;
    }

    private long frame(long ms) {
        return ms == Long.MAX_VALUE ? Long.MAX_VALUE : (ms * rate + 500) / 1000;
    }

    public void block(int frames, Sink sink) throws java.io.IOException {
        long start = position, end = position + frames;
        while (part < parts.size()) {
            long from = frame(parts.get(part)[0]), to = frame(parts.get(part)[1]);
            long a = Math.max(start, from), b = Math.min(end, to);
            if (b > a) sink.keep((int) (a - start), (int) (b - a));
            if (to > end) break;
            part++;
        }
        position = end;
    }

    public boolean finished() {
        return part >= parts.size();
    }

    public static int[] window(long ptsUs, long startUs, long endUs, int rate, int frames) {
        long at = Math.floorDiv(ptsUs * rate + 500000L, 1000000L);
        long from = startUs > 0 ? (startUs * rate + 500000L) / 1000000L - at : 0;
        long to = endUs >= 0 ? (endUs * rate + 500000L) / 1000000L - at : frames;
        return new int[]{(int) Math.max(0, Math.min(frames, from)), (int) Math.max(0, Math.min(frames, to))};
    }

    public static byte[] wavHeader(int rate, int channels, long dataBytes) {
        java.nio.ByteBuffer h = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        h.put(new byte[]{'R', 'I', 'F', 'F'}).putInt((int) (36 + dataBytes));
        h.put(new byte[]{'W', 'A', 'V', 'E', 'f', 'm', 't', ' '}).putInt(16).putShort((short) 1);
        h.putShort((short) channels).putInt(rate).putInt(rate * channels * 2);
        h.putShort((short) (channels * 2)).putShort((short) 16);
        h.put(new byte[]{'d', 'a', 't', 'a'}).putInt((int) dataBytes);
        return h.array();
    }
}
