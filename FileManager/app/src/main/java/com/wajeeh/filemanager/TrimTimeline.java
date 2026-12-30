package com.wajeeh.filemanager;

import java.util.ArrayList;
import java.util.List;

public final class TrimTimeline {
    private volatile List<long[]> parts = new ArrayList<long[]>();

    public TrimTimeline(long sourceLengthMs) {
        parts.add(new long[]{0, sourceLengthMs});
    }

    public long length() {
        long n = 0;
        for (long[] p : parts) n += p[1] - p[0];
        return n;
    }

    public long toSource(long t) {
        if (t < 0) t = 0;
        for (long[] p : parts) {
            long n = p[1] - p[0];
            if (t < n) return p[0] + t;
            t -= n;
        }
        return parts.get(parts.size() - 1)[1];
    }

    public long toEdited(long source) {
        long before = 0;
        for (long[] p : parts) {
            if (source < p[0]) return before;
            if (source < p[1]) return before + source - p[0];
            before += p[1] - p[0];
        }
        return before;
    }

    public boolean keptUs(long us) {
        for (long[] p : parts) {
            if (us >= p[0] * 1000 && us < p[1] * 1000) return true;
        }
        return false;
    }

    private static final long TOLERANCE_MS = 40;

    public long jumpFrom(long source) {
        for (long[] p : parts) {
            if (source < p[0]) return p[0] - source <= TOLERANCE_MS ? -1 : p[0];
            if (source < p[1]) return -1;
        }
        return -2;
    }

    public List<long[]> range(long a, long b) {
        List<long[]> out = new ArrayList<long[]>();
        long before = 0;
        for (long[] p : parts) {
            long n = p[1] - p[0];
            long from = Math.max(a - before, 0), to = Math.min(b - before, n);
            if (to > from) out.add(new long[]{p[0] + from, p[0] + to});
            before += n;
        }
        return out;
    }

    public boolean keep(long a, long b) {
        List<long[]> r = range(a, b);
        if (r.isEmpty()) return false;
        parts = r;
        return true;
    }

    public boolean remove(long a, long b) {
        List<long[]> r = range(0, a);
        r.addAll(range(b, length()));
        if (r.isEmpty() || b <= a) return false;
        parts = r;
        return true;
    }

    public boolean unchanged(long sourceLengthMs) {
        return parts.size() == 1 && parts.get(0)[0] == 0 && parts.get(0)[1] == sourceLengthMs;
    }
}
