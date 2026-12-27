package com.wajeeh.fmedit;

import java.util.List;

/**
 * Decides, sample by sample, which decoded sound is kept. Parts are {fromMs, toMs} of the original, in order;
 * toMs = Long.MAX_VALUE means to the end. No Android classes (tested on a computer).
 */
public final class PcmCutter {
    public interface Sink {
        /** Keep "frames" frames of the block just given, starting at frame "from". */
        void keep(int from, int frames) throws java.io.IOException;
    }

    private final List<long[]> parts;
    private final int rate;
    private long position;   // frames of the original seen so far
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
            if (to > end) break;   // this part goes on in the next block
            part++;
        }
        position = end;
    }

    /** True when nothing later in the file is wanted. */
    public boolean finished() {
        return part >= parts.size();
    }

    /**
     * {first, end} frame of a decoded block that lies inside startUs to endUs (endUs < 0 = no end). Both cut
     * points and the block's own place are rounded to the nearest frame, so parts never gain or lose one.
     */
    public static int[] window(long ptsUs, long startUs, long endUs, int rate, int frames) {
        long at = Math.floorDiv(ptsUs * rate + 500000L, 1000000L);
        long from = startUs > 0 ? (startUs * rate + 500000L) / 1000000L - at : 0;
        long to = endUs >= 0 ? (endUs * rate + 500000L) / 1000000L - at : frames;
        return new int[]{(int) Math.max(0, Math.min(frames, from)), (int) Math.max(0, Math.min(frames, to))};
    }

    /** The 44 bytes at the start of a 16-bit PCM WAV file. */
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
