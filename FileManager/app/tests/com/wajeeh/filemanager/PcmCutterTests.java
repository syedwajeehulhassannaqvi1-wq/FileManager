package com.wajeeh.filemanager;

import com.wajeeh.fmedit.PcmCutter;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

public class PcmCutterTests {
    public static void main(String[] args) throws Exception {
        Random r = new Random(3);
        for (int rate : new int[]{8000, 11025, 22050, 44100, 48000, 96000}) {
            List<long[]> parts = new ArrayList<long[]>();
            parts.add(new long[]{5, 1001});
            parts.add(new long[]{2000, 2001});
            parts.add(new long[]{3333, Long.MAX_VALUE});
            final List<Long> got = new ArrayList<Long>();
            PcmCutter c = new PcmCutter(parts, rate, 0);
            final long[] base = {0};
            long total = rate * 5L;
            while (base[0] < total) {
                int n = (int) Math.min(total - base[0], 1 + r.nextInt(4000));
                c.block(n, new PcmCutter.Sink() {
                    public void keep(int from, int frames) {
                        for (int i = 0; i < frames; i++) got.add(base[0] + from + i);
                    }
                });
                base[0] += n;
            }
            List<Long> want = new ArrayList<Long>();
            for (long[] p : parts) {
                long a = (p[0] * rate + 500) / 1000, b = p[1] == Long.MAX_VALUE ? total : (p[1] * rate + 500) / 1000;
                for (long i = a; i < b; i++) want.add(i);
            }
            if (!got.equals(want)) throw new AssertionError("rate " + rate);
        }
        if (PcmCutter.wavHeader(44100, 2, 4).length != 44) throw new AssertionError("header");
        System.out.println("PcmCutter tests passed");
    }
}
