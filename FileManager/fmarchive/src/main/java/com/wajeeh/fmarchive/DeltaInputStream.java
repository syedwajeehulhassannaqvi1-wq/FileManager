package com.wajeeh.fmarchive;

import java.io.IOException;
import java.io.InputStream;

/** Undoes the "delta" filter (used by 7z and xz for sound and picture data). */
public final class DeltaInputStream extends InputStream {

    private final InputStream in;
    private final int distance;
    private final byte[] history = new byte[256];
    private int hpos;

    public DeltaInputStream(InputStream in, int distance) throws IOException {
        if (distance < 1 || distance > 256) throw new IOException("Delta filter distance is not valid");
        this.in = in;
        this.distance = distance;
    }

    @Override
    public int read() throws IOException {
        byte[] one = new byte[1];
        int n = read(one, 0, 1);
        return n <= 0 ? -1 : (one[0] & 0xFF);
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
        int n = in.read(b, off, len);
        if (n <= 0) return n;
        for (int i = 0; i < n; i++) {
            byte v = (byte) (b[off + i] + history[(hpos + 256 - distance) & 0xFF]);
            history[hpos & 0xFF] = v;
            hpos = (hpos + 1) & 0xFF;
            b[off + i] = v;
        }
        return n;
    }

    @Override
    public void close() throws IOException {
        in.close();
    }
}
